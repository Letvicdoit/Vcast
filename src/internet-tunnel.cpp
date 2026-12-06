/*
Vcast - cast OBS to TVs and players on your local network
Copyright (C) 2026 Victor Abah and Vcast contributors

This program is free software; you can redistribute it and/or modify
it under the terms of the GNU General Public License as published by
the Free Software Foundation; either version 2 of the License, or
(at your option) any later version.

This program is distributed in the hope that it will be useful,
but WITHOUT ANY WARRANTY; without even the implied warranty of
MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
GNU General Public License for more details.

You should have received a copy of the GNU General Public License along
with this program. If not, see <https://www.gnu.org/licenses/>
*/

#include "internet-tunnel.h"

#include "cast-manager.h"

#include <obs-module.h>
#include <plugin-support.h>
#include <util/platform.h>

#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QProcess>
#include <QRegularExpression>
#include <QSysInfo>

#ifdef _WIN32
#include <windows.h>
#else
#include <csignal>
#include <unistd.h>
#ifdef __linux__
#include <sys/prctl.h>
#endif
#endif

namespace vcast {

namespace {

const char *const kReleaseBase = "https://github.com/cloudflare/cloudflared/releases/latest/download/";

QString config_dir()
{
	char *dir = obs_module_config_path("");
	QString result = dir ? QString::fromUtf8(dir) : QString();
	if (dir) {
		os_mkdirs(dir);
		bfree(dir);
	}
	return result;
}

bool is_arm64()
{
	QString arch = QSysInfo::currentCpuArchitecture();
	return arch == "arm64" || arch == "aarch64";
}

#ifdef _WIN32
/* cloudflared is put in a job that Windows ends when OBS exits, even if OBS crashes. */
void kill_with_obs(qint64 pid)
{
	static HANDLE job = []() {
		HANDLE j = CreateJobObjectW(nullptr, nullptr);
		if (j) {
			JOBOBJECT_EXTENDED_LIMIT_INFORMATION info = {};
			info.BasicLimitInformation.LimitFlags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;
			SetInformationJobObject(j, JobObjectExtendedLimitInformation, &info, sizeof(info));
		}
		return j;
	}();
	if (!job || pid <= 0)
		return;
	HANDLE process = OpenProcess(PROCESS_SET_QUOTA | PROCESS_TERMINATE, FALSE, (DWORD)pid);
	if (process) {
		AssignProcessToJobObject(job, process);
		CloseHandle(process);
	}
}
#endif

} // namespace

InternetTunnel &InternetTunnel::instance()
{
	/* Never deleted: it must outlive OBS's Qt objects until shutdown, and stop()
	 * has already ended its processes by then. */
	static InternetTunnel *tunnel = new InternetTunnel();
	return *tunnel;
}

InternetTunnel::InternetTunnel()
{
	timeout_.setSingleShot(true);
	connect(&timeout_, &QTimer::timeout, this,
		[this]() { fail(QString::fromUtf8(obs_module_text("Vcast.Internet.Timeout"))); });
	/* The tunnel only makes sense while Vcast's stream server runs. */
	connect(&watchdog_, &QTimer::timeout, this, [this]() {
		if (active() && !CastManager::instance().sharing())
			stop();
	});
	watchdog_.start(2000);
	/* cloudflared may not print the "registered" line in every version. */
	ready_fallback_.setSingleShot(true);
	connect(&ready_fallback_, &QTimer::timeout, this, [this]() {
		if (state_ == State::Starting && !url_.isEmpty())
			setState(State::Ready);
	});
}

QString InternetTunnel::binaryPath()
{
	QByteArray custom = qgetenv("VCAST_CLOUDFLARED");
	if (!custom.isEmpty())
		return QString::fromLocal8Bit(custom);
#ifdef _WIN32
	return config_dir() + "cloudflared.exe";
#else
	return config_dir() + "cloudflared";
#endif
}

QString InternetTunnel::downloadUrl()
{
#if defined(_WIN32)
	return QString(kReleaseBase) + "cloudflared-windows-amd64.exe";
#elif defined(__APPLE__)
	return QString(kReleaseBase) + (is_arm64() ? "cloudflared-darwin-arm64.tgz" : "cloudflared-darwin-amd64.tgz");
#else
	return QString(kReleaseBase) + (is_arm64() ? "cloudflared-linux-arm64" : "cloudflared-linux-amd64");
#endif
}

void InternetTunnel::setState(State state)
{
	state_ = state;
	if (state != State::Downloading && state != State::Starting)
		timeout_.stop();
	emit changed();
}

void InternetTunnel::start(uint16_t port)
{
	if (active())
		return;
	port_ = port;
	url_.clear();
	error_.clear();
	log_.clear();
	if (QFileInfo(binaryPath()).isExecutable())
		launch();
	else
		download();
}

void InternetTunnel::stop()
{
	timeout_.stop();
	ready_fallback_.stop();
	if (downloader_) {
		downloader_->disconnect(this);
		downloader_->kill();
		downloader_->waitForFinished(2000);
		downloader_->deleteLater();
		downloader_ = nullptr;
	}
	if (process_) {
		process_->disconnect(this);
		process_->kill();
		process_->waitForFinished(3000);
		process_->deleteLater();
		process_ = nullptr;
		obs_log(LOG_INFO, "internet link stopped");
	}
	url_.clear();
	if (state_ != State::Off)
		setState(State::Off);
}

void InternetTunnel::fail(const QString &message)
{
	obs_log(LOG_WARNING, "internet link failed: %s", message.toUtf8().constData());
	stop();
	error_ = message;
	setState(State::Failed);
}

void InternetTunnel::download()
{
	QString target = binaryPath();
	QString url = downloadUrl();
	bool archive = url.endsWith(".tgz");
	QString file = archive ? config_dir() + "cloudflared.tgz" : target + ".part";
	QFile::remove(file);

	obs_log(LOG_INFO, "downloading cloudflared from %s", url.toUtf8().constData());
	setState(State::Downloading);
	timeout_.start(5 * 60 * 1000);

	downloader_ = new QProcess(this);
	downloader_->setProcessChannelMode(QProcess::MergedChannels);
	connect(downloader_, &QProcess::finished, this,
		[this, target, file, archive](int code, QProcess::ExitStatus status) {
			QString output = QString::fromLocal8Bit(downloader_->readAll()).trimmed();
			downloader_->deleteLater();
			downloader_ = nullptr;
			if (status != QProcess::NormalExit || code != 0 || !QFileInfo(file).size()) {
				QFile::remove(file);
				fail(QString::fromUtf8(obs_module_text("Vcast.Internet.DownloadFailed")) +
				     (output.isEmpty() ? QString() : "\n" + output.right(300)));
				return;
			}
			if (archive) {
				/* macOS: the release is a .tgz holding the cloudflared binary. */
				int rc = QProcess::execute("tar",
							   {"-xzf", file, "-C", QFileInfo(target).absolutePath()});
				QFile::remove(file);
				if (rc != 0) {
					fail(QString::fromUtf8(obs_module_text("Vcast.Internet.DownloadFailed")));
					return;
				}
			} else {
				QFile::remove(target);
				if (!QFile::rename(file, target)) {
					fail(QString::fromUtf8(obs_module_text("Vcast.Internet.DownloadFailed")));
					return;
				}
			}
			QFile::setPermissions(target, QFile::permissions(target) | QFileDevice::ExeOwner |
							      QFileDevice::ReadOwner);
			launch();
		});
	connect(downloader_, &QProcess::errorOccurred, this, [this](QProcess::ProcessError error) {
		if (error == QProcess::FailedToStart)
			fail(QString::fromUtf8(obs_module_text("Vcast.Internet.DownloadFailed")) + "\n(curl)");
	});
#ifdef _WIN32
	/* curl.exe ships with Windows 10 (1803) and later. */
	downloader_->start("curl.exe", {"-fsSL", "--retry", "2", "-o", file, url});
#else
	downloader_->start("curl", {"-fsSL", "--retry", "2", "-o", file, url});
#endif
}

void InternetTunnel::launch()
{
	QString bin = binaryPath();
	QString origin = QString("http://127.0.0.1:%1").arg(port_);
	obs_log(LOG_INFO, "starting internet link: %s tunnel --url %s", bin.toUtf8().constData(),
		origin.toUtf8().constData());
	setState(State::Starting);
	timeout_.start(60 * 1000);

	process_ = new QProcess(this);
	process_->setProcessChannelMode(QProcess::MergedChannels);
	connect(process_, &QProcess::readyRead, this, &InternetTunnel::onOutput);
	connect(process_, &QProcess::finished, this, [this](int code, QProcess::ExitStatus) {
		QString tail = log_.trimmed().right(240);
		fail(QString(obs_module_text("Vcast.Internet.Exited")).arg(code) +
		     (tail.isEmpty() ? QString() : "\n" + tail));
	});
	connect(process_, &QProcess::errorOccurred, this, [this](QProcess::ProcessError error) {
		if (error == QProcess::FailedToStart)
			fail(QString::fromUtf8(obs_module_text("Vcast.Internet.CantStart")));
	});
#ifdef _WIN32
	connect(process_, &QProcess::started, this, [this]() { kill_with_obs(process_ ? process_->processId() : 0); });
#else
	process_->setChildProcessModifier([]() {
#ifdef __linux__
		/* End cloudflared if OBS exits or crashes. */
		prctl(PR_SET_PDEATHSIG, SIGTERM);
#endif
		/* Don't hand OBS's open files and sockets (such as the stream port) to cloudflared. */
		long max = sysconf(_SC_OPEN_MAX);
		if (max < 0 || max > 65536)
			max = 65536;
		for (int fd = 3; fd < (int)max; fd++)
			close(fd);
	});
#endif
	process_->start(bin, {"tunnel", "--no-autoupdate", "--url", origin});
}

void InternetTunnel::onOutput()
{
	if (!process_)
		return;
	QString chunk = QString::fromLocal8Bit(process_->readAll());
	log_ += chunk;
	if (log_.size() > 20000)
		log_ = log_.right(10000);

	if (url_.isEmpty()) {
		static const QRegularExpression re("https://(?!api\\.)[a-z0-9-]+\\.trycloudflare\\.com");
		QRegularExpressionMatch m = re.match(log_);
		if (m.hasMatch()) {
			url_ = m.captured(0);
			obs_log(LOG_INFO, "internet link: %s", url_.toUtf8().constData());
			ready_fallback_.start(15000);
			emit changed();
		}
	}
	if (!url_.isEmpty() && state_ == State::Starting && log_.contains("Registered tunnel connection"))
		setState(State::Ready);
}

} // namespace vcast
