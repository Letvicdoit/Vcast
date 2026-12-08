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

#include "dlna.h"

#include <obs.h>

#include <memory>
#include <mutex>
#include <string>
#include <vector>

namespace vcast {

/*
 * OBS-to-OBS: sends this OBS's Program (the Vcast output's H.264 + AAC) into a
 * "Vcast Screen Receiver" source of another OBS on the network, using the same
 * protocol as the Vcast phone apps (docs/protocol.md). Works on any LAN or
 * hotspot, with no internet.
 */

/* Finds other OBS's Vcast receivers (UDP "VCAST?" on port 48689). This OBS's own
 * receivers are left out. With unicast_ip set, only that address is asked.
 * Blocks for about timeout_ms. */
std::vector<DlnaDevice> obs_receivers_discover(int timeout_ms, const std::string &unicast_ip = std::string());

/* A device for a receiver typed by address ("ip" or "ip:port", default port 48690). */
bool obs_receiver_from_address(const std::string &text, DlnaDevice &device);

class ObsLink;

class ObsLinks {
public:
	static ObsLinks &instance();

	/* Blocking: connects to the receiver and starts sending the Program to it. */
	bool add(const DlnaDevice &device, std::string *error);
	/* Blocking: says goodbye to the receiver and stops sending. */
	void remove(const DlnaDevice &device);
	void remove_all();

	/* Called from the Vcast output for every encoded packet. */
	void on_packet(obs_output_t *output, const encoder_packet *packet);

private:
	ObsLinks() = default;
	std::mutex mutex_;
	std::vector<std::shared_ptr<ObsLink>> links_;
};

} // namespace vcast
