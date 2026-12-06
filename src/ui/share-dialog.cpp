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

#include "ui/share-dialog.h"

#include "cast-manager.h"
#include "internet-tunnel.h"
#include "third-party/qrcodegen/qrcodegen.hpp"

#include <obs-module.h>

#include <QApplication>
#include <QCheckBox>
#include <QClipboard>
#include <QDialogButtonBox>
#include <QGroupBox>
#include <QHBoxLayout>
#include <QImage>
#include <QLabel>
#include <QLineEdit>
#include <QPainter>
#include <QPixmap>
#include <QPointer>
#include <QPushButton>
#include <QTimer>
#include <QVBoxLayout>

using vcast::CastManager;
using vcast::InternetTunnel;

#define T(key) obs_module_text(key)

namespace {

/* QR code for text as a pixmap about size px wide (white quiet zone included). */
QPixmap qr_pixmap(const QString &text, int size)
{
	if (text.isEmpty())
		return QPixmap();
	qrcodegen::QrCode qr = qrcodegen::QrCode::encodeText(text.toUtf8().constData(), qrcodegen::QrCode::Ecc::MEDIUM);
	const int border = 2;
	int modules = qr.getSize() + border * 2;
	int scale = qMax(1, size / modules);
	QImage image(modules * scale, modules * scale, QImage::Format_RGB32);
	image.fill(Qt::white);
	QPainter painter(&image);
	for (int y = 0; y < qr.getSize(); y++)
		for (int x = 0; x < qr.getSize(); x++)
			if (qr.getModule(x, y))
				painter.fillRect((x + border) * scale, (y + border) * scale, scale, scale, Qt::black);
	painter.end();
	return QPixmap::fromImage(image);
}

/* "http://192.168.1.20:8090" from the stream URL. */
QString local_base()
{
	QString url = QString::fromStdString(CastManager::instance().stream_url());
	int slash = url.indexOf('/', 7); // after "http://"
	return slash > 0 ? url.left(slash) : url;
}

QLineEdit *read_only_edit(QWidget *parent)
{
	auto *edit = new QLineEdit(parent);
	edit->setReadOnly(true);
	edit->setMinimumWidth(300);
	return edit;
}

QPushButton *copy_button(QLineEdit *edit, QWidget *parent)
{
	auto *button = new QPushButton(T("Vcast.Copy"), parent);
	QObject::connect(button, &QPushButton::clicked, edit, [edit]() {
		if (!edit->text().isEmpty())
			QApplication::clipboard()->setText(edit->text());
	});
	return button;
}

} // namespace

ShareDialog::ShareDialog(QWidget *parent) : QDialog(parent)
{
	setWindowTitle(T("Vcast.Share.Title"));
	setAttribute(Qt::WA_DeleteOnClose);
	setMinimumWidth(680);
	auto *layout = new QVBoxLayout(this);
	/* Grow the window when a status message gets longer instead of clipping text. */
	layout->setSizeConstraint(QLayout::SetMinimumSize);

	auto *intro = new QLabel(T("Vcast.Share.Intro"), this);
	intro->setWordWrap(true);
	layout->addWidget(intro);

	/* Same Wi-Fi / hotspot */
	auto *localBox = new QGroupBox(T("Vcast.Share.Local"), this);
	auto *localRow = new QHBoxLayout(localBox);
	localQr_ = new QLabel(localBox);
	localQr_->setFixedSize(170, 170);
	localQr_->setAlignment(Qt::AlignCenter);
	localRow->addWidget(localQr_);
	auto *localCol = new QVBoxLayout();
	auto *localHint = new QLabel(T("Vcast.Share.LocalHint"), localBox);
	localHint->setWordWrap(true);
	localCol->addWidget(localHint);
	auto *urlRow = new QHBoxLayout();
	localUrl_ = read_only_edit(localBox);
	localCopy_ = copy_button(localUrl_, localBox);
	urlRow->addWidget(localUrl_, 1);
	urlRow->addWidget(localCopy_);
	localCol->addLayout(urlRow);
	auto *streamHint = new QLabel(T("Vcast.Share.StreamHint"), localBox);
	streamHint->setWordWrap(true);
	localCol->addWidget(streamHint);
	auto *streamRow = new QHBoxLayout();
	streamUrl_ = read_only_edit(localBox);
	streamCopy_ = copy_button(streamUrl_, localBox);
	streamRow->addWidget(streamUrl_, 1);
	streamRow->addWidget(streamCopy_);
	localCol->addLayout(streamRow);
	localStatus_ = new QLabel(localBox);
	localStatus_->setWordWrap(true);
	localCol->addWidget(localStatus_);
	startButton_ = new QPushButton(T("Vcast.StartLink"), localBox);
	localCol->addWidget(startButton_, 0, Qt::AlignLeft);
	autoStart_ = new QCheckBox(T("Vcast.Share.AutoStart"), localBox);
	autoStart_->setChecked(CastManager::instance().settings().auto_share);
	localCol->addWidget(autoStart_);
	localCol->addStretch(1);
	localRow->addLayout(localCol, 1);
	layout->addWidget(localBox);

	/* Over the internet */
	auto *netBox = new QGroupBox(T("Vcast.Share.Internet"), this);
	auto *netRow = new QHBoxLayout(netBox);
	internetQr_ = new QLabel(netBox);
	internetQr_->setFixedSize(170, 170);
	internetQr_->setAlignment(Qt::AlignCenter);
	netRow->addWidget(internetQr_);
	auto *netCol = new QVBoxLayout();
	internetInfo_ = new QLabel(netBox);
	internetInfo_->setWordWrap(true);
	netCol->addWidget(internetInfo_);
	internetButton_ = new QPushButton(netBox);
	netCol->addWidget(internetButton_, 0, Qt::AlignLeft);
	internetStatus_ = new QLabel(netBox);
	internetStatus_->setWordWrap(true);
	internetStatus_->setTextInteractionFlags(Qt::TextSelectableByMouse);
	netCol->addWidget(internetStatus_);
	auto *netUrlRow = new QHBoxLayout();
	internetUrl_ = read_only_edit(netBox);
	internetCopy_ = copy_button(internetUrl_, netBox);
	netUrlRow->addWidget(internetUrl_, 1);
	netUrlRow->addWidget(internetCopy_);
	netCol->addLayout(netUrlRow);
	netCol->addStretch(1);
	netRow->addLayout(netCol, 1);
	layout->addWidget(netBox);

	auto *bottom = new QHBoxLayout();
	viewers_ = new QLabel(this);
	bottom->addWidget(viewers_, 1);
	auto *buttons = new QDialogButtonBox(QDialogButtonBox::Close, this);
	bottom->addWidget(buttons);
	layout->addLayout(bottom);

	connect(buttons, &QDialogButtonBox::rejected, this, &QDialog::close);
	connect(startButton_, &QPushButton::clicked, this, &ShareDialog::startLink);
	connect(internetButton_, &QPushButton::clicked, this, &ShareDialog::toggleInternet);
	connect(autoStart_, &QCheckBox::toggled, this, [](bool on) {
		auto &settings = CastManager::instance().settings();
		settings.auto_share = on;
		settings.save();
	});
	connect(&InternetTunnel::instance(), &InternetTunnel::changed, this, &ShareDialog::refresh);
	auto *timer = new QTimer(this);
	connect(timer, &QTimer::timeout, this, &ShareDialog::refresh);
	timer->start(1000);
	refresh();
}

void ShareDialog::startLink()
{
	auto &manager = CastManager::instance();
	if (manager.sharing())
		return;
	std::string error;
	if (!manager.start_sharing(&error))
		localStatus_->setText(QString::fromStdString(error));
	refresh();
}

void ShareDialog::toggleInternet()
{
	auto &tunnel = InternetTunnel::instance();
	if (tunnel.active()) {
		tunnel.stop();
		return;
	}
	auto &manager = CastManager::instance();
	if (!manager.sharing()) {
		startLink();
		if (!manager.sharing())
			return;
	}
	tunnel.start(manager.port());
	refresh();
}

void ShareDialog::refresh()
{
	auto &manager = CastManager::instance();
	auto &tunnel = InternetTunnel::instance();
	bool sharing = manager.sharing();

	QString local = sharing ? local_base() + "/tv" : QString();
	if (local != shownLocal_) {
		shownLocal_ = local;
		localUrl_->setText(local);
		streamUrl_->setText(sharing ? QString::fromStdString(manager.stream_url()) : QString());
		localQr_->setPixmap(qr_pixmap(local, 170));
		if (local.isEmpty())
			localQr_->setText(T("Vcast.Share.NoQr"));
	}
	localCopy_->setEnabled(sharing);
	streamCopy_->setEnabled(sharing);
	startButton_->setVisible(!sharing);
	if (sharing)
		localStatus_->clear();
	else if (localStatus_->text().isEmpty())
		localStatus_->setText(T("Vcast.LinkOff"));

	const auto &settings = manager.settings();
	double mbps = (settings.video_bitrate + settings.audio_bitrate) / 1000.0;
	internetInfo_->setText(QString(T("Vcast.Share.InternetHint")).arg(mbps, 0, 'f', 1));
	internetButton_->setText(tunnel.active() ? T("Vcast.Share.InternetStop") : T("Vcast.Share.InternetStart"));

	QString status;
	switch (tunnel.state()) {
	case InternetTunnel::State::Off:
		status = T("Vcast.Share.InternetOff");
		break;
	case InternetTunnel::State::Downloading:
		status = T("Vcast.Share.Downloading");
		break;
	case InternetTunnel::State::Starting:
		status = tunnel.url().isEmpty() ? T("Vcast.Share.Starting") : T("Vcast.Share.Connecting");
		break;
	case InternetTunnel::State::Ready:
		status = T("Vcast.Share.InternetReady");
		break;
	case InternetTunnel::State::Failed:
		status = QString(T("Vcast.Share.InternetFailed"))
				 .arg(tunnel.error().toHtmlEscaped().replace("\n", "<br>"));
		break;
	}
	if (internetStatus_->text() != status) {
		internetStatus_->setText(status);
		/* Wrapped labels changed height: fit the window to them again. */
		QTimer::singleShot(0, this, [this]() { adjustSize(); });
	}

	QString internet = tunnel.url().isEmpty() ? QString() : tunnel.url() + "/tv";
	if (internet != shownInternet_) {
		shownInternet_ = internet;
		internetUrl_->setText(internet);
		internetQr_->setPixmap(qr_pixmap(internet, 170));
		if (internet.isEmpty())
			internetQr_->setText(T("Vcast.Share.NoQr"));
	}
	internetCopy_->setEnabled(!internet.isEmpty());

	viewers_->setText(sharing ? QString(T("Vcast.Viewers")).arg(manager.client_count()) : QString());
}

void showShareDialog(QWidget *parent)
{
	static QPointer<ShareDialog> dialog;
	auto &manager = CastManager::instance();
	if (!manager.sharing()) {
		std::string error;
		manager.start_sharing(&error); // the dialog shows "not sharing" if this failed
	}
	if (!dialog)
		dialog = new ShareDialog(parent);
	dialog->show();
	dialog->raise();
	dialog->activateWindow();
}
