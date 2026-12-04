/*
Vcast - cast OBS to TVs and players on your local network
Copyright (C) 2026 Victor Abah and Vcast contributors

This program is free software; you can redistribute it and/or modify
it under the terms of the GNU General Public License as published by
the Free Software Foundation; either version 2 of the License, or
(at your option) any later version.
*/

/*
 * Drives a DLNA renderer with the OBS plugin's real sender code (src/dlna.cpp), without OBS.
 * Used by run-tv-renderer-interop.sh to prove that Vcast TV is found and controlled by OBS.
 *
 * Usage: dlna-sender-harness <unicast-ip|multicast> <expected-udn> <stream-url>
 * Exit code 0 when the renderer was discovered, accepted SetAVTransportURI+Play and Stop.
 */
#include "dlna.h"
#include "http-server.h" // extern declarations of the two constants defined below
#include "net-util.h"

#include <obs-module.h>
#include <plugin-support.h>

#include <chrono>
#include <cstdarg>
#include <cstdio>
#include <string>
#include <thread>

extern "C" {
const char *PLUGIN_NAME = "vcast-harness";
const char *PLUGIN_VERSION = "0";
void obs_log(int level, const char *format, ...)
{
	va_list args;
	va_start(args, format);
	fprintf(stderr, "[obs %d] ", level);
	vfprintf(stderr, format, args);
	fprintf(stderr, "\n");
	va_end(args);
}
void blogva(int, const char *, va_list) {}
}

namespace vcast {
const char *const kStreamMimeType = "video/mp2t";
const char *const kDlnaContentFeatures = "DLNA.ORG_OP=00;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000";
}

int main(int argc, char **argv)
{
	if (argc < 4) {
		fprintf(stderr, "usage: %s <unicast-ip|multicast> <udn> <url>\n", argv[0]);
		return 2;
	}
	std::string mode = argv[1], udn = argv[2], url = argv[3];
	vcast::net_init();
	auto devices = vcast::dlna_discover(3000, mode == "multicast" ? std::string() : mode);
	const vcast::DlnaDevice *tv = nullptr;
	for (auto &d : devices) {
		printf("found '%s' udn=%s model=%s control=%s\n", d.name.c_str(), d.udn.c_str(), d.model.c_str(),
		       d.control_url.c_str());
		if (d.udn == udn)
			tv = &d;
	}
	if (!tv) {
		printf("FAIL: renderer %s not discovered\n", udn.c_str());
		return 1;
	}
	std::string err;
	if (!vcast::dlna_play(*tv, url, "OBS Program", &err)) {
		printf("FAIL: dlna_play: %s\n", err.c_str());
		return 1;
	}
	printf("PLAY OK\n");
	fflush(stdout);
	std::this_thread::sleep_for(std::chrono::milliseconds(1500));
	if (!vcast::dlna_stop(*tv, &err)) {
		printf("FAIL: dlna_stop: %s\n", err.c_str());
		return 1;
	}
	printf("STOP OK\n");
	return 0;
}
