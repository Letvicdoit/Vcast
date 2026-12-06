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

#pragma once

#include <QObject>
#include <QString>
#include <QTimer>

class QProcess;

namespace vcast {

/*
 * "Over the internet" link: runs Cloudflare's free quick tunnel (cloudflared,
 * Apache-2.0) so viewers anywhere can open the OBS Program at a random
 * https://<words>.trycloudflare.com address. No account or router setup is
 * needed, so it also works behind mobile hotspots and carrier-grade NAT.
 * cloudflared is downloaded once into the plugin's config folder on first use
 * (VCAST_CLOUDFLARED may point to an existing binary instead). UI thread only.
 */
class InternetTunnel : public QObject {
	Q_OBJECT
public:
	enum class State { Off, Downloading, Starting, Ready, Failed };

	static InternetTunnel &instance();

	/* Tunnels http://127.0.0.1:port (the Vcast stream server). */
	void start(uint16_t port);
	void stop();

	State state() const { return state_; }
	bool active() const
	{
		return state_ == State::Downloading || state_ == State::Starting || state_ == State::Ready;
	}
	/* "https://<words>.trycloudflare.com" once known (may still be connecting). */
	QString url() const { return url_; }
	QString error() const { return error_; }

signals:
	void changed();

private:
	InternetTunnel();
	static QString binaryPath();
	static QString downloadUrl();
	void download();
	void launch();
	void fail(const QString &message);
	void setState(State state);
	void onOutput();

	State state_ = State::Off;
	uint16_t port_ = 0;
	QString url_;
	QString error_;
	QString log_;
	QProcess *process_ = nullptr;
	QProcess *downloader_ = nullptr;
	QTimer timeout_;
	QTimer watchdog_;
	QTimer ready_fallback_;
};

} // namespace vcast
