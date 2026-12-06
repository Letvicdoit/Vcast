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

#include <QDialog>

class QCheckBox;
class QLabel;
class QLineEdit;
class QPushButton;

/*
 * "Share the OBS Program": a browser link (and QR code) for viewers on the same
 * Wi-Fi or hotspot, and an optional internet link (Cloudflare quick tunnel) for
 * viewers anywhere. Non-modal; showShareDialog() opens or raises the one window.
 */
class ShareDialog : public QDialog {
	Q_OBJECT
public:
	explicit ShareDialog(QWidget *parent = nullptr);

private slots:
	void refresh();
	void toggleInternet();
	void startLink();

private:
	QLabel *localQr_;
	QLineEdit *localUrl_;
	QLineEdit *streamUrl_;
	QPushButton *localCopy_;
	QPushButton *streamCopy_;
	QPushButton *startButton_;
	QLabel *localStatus_;
	QCheckBox *autoStart_;
	QLabel *internetInfo_;
	QPushButton *internetButton_;
	QLabel *internetStatus_;
	QLabel *internetQr_;
	QLineEdit *internetUrl_;
	QPushButton *internetCopy_;
	QLabel *viewers_;
	QString shownLocal_;
	QString shownInternet_;
};

/* Starts the link if needed and shows the share window. */
void showShareDialog(QWidget *parent);
