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

#include "obs-link.h"

#include "net-util.h"
#include "receiver/receiver-source.h"

#include <plugin-support.h>
#include <util/platform.h>

#include <algorithm>
#include <atomic>
#include <condition_variable>
#include <cstdlib>
#include <cstring>
#include <deque>
#include <thread>

#ifndef _WIN32
#include <sys/select.h>
#endif

namespace vcast {

namespace {

constexpr uint16_t kDiscoveryPort = 48689;
constexpr uint16_t kDefaultStreamPort = 48690;

constexpr uint8_t kHello = 0x01;
constexpr uint8_t kVideoConfig = 0x10;
constexpr uint8_t kVideoFrame = 0x11;
constexpr uint8_t kVideoKeyframe = 0x12;
constexpr uint8_t kAudioConfig = 0x20;
constexpr uint8_t kAudioFrame = 0x21;
constexpr uint8_t kPing = 0x30;
constexpr uint8_t kBye = 0x31;

/* More than this waiting (a slow network): drop it and restart at the next keyframe. */
constexpr size_t kMaxQueuedBytes = 6 * 1024 * 1024;
constexpr int kReconnectMs = 2000;

int wait_readable(vcast_socket_t s, int timeout_ms)
{
	fd_set rfds;
	FD_ZERO(&rfds);
	FD_SET(s, &rfds);
	timeval tv{timeout_ms / 1000, (timeout_ms % 1000) * 1000};
	return select((int)s + 1, &rfds, nullptr, nullptr, &tv);
}

std::string json_escape(const std::string &s)
{
	std::string out;
	for (char c : s) {
		if (c == '"' || c == '\\') {
			out += '\\';
			out += c;
		} else if ((unsigned char)c >= 0x20) {
			out += c;
		}
	}
	return out;
}

/* Reads a string value from the small JSON the receivers answer with. */
std::string json_string(const std::string &json, const std::string &key)
{
	size_t at = json.find("\"" + key + "\"");
	if (at == std::string::npos)
		return std::string();
	at = json.find('"', json.find(':', at) + 1);
	if (at == std::string::npos)
		return std::string();
	std::string out;
	for (size_t i = at + 1; i < json.size() && json[i] != '"'; i++) {
		if (json[i] == '\\' && i + 1 < json.size())
			i++;
		out += json[i];
	}
	return out;
}

long json_int(const std::string &json, const std::string &key)
{
	size_t at = json.find("\"" + key + "\"");
	if (at == std::string::npos)
		return 0;
	at = json.find(':', at);
	return at == std::string::npos ? 0 : strtol(json.c_str() + at + 1, nullptr, 10);
}

DlnaDevice make_device(const std::string &ip, uint16_t port, const std::string &name)
{
	DlnaDevice d;
	d.ip = ip;
	d.vcast_port = port;
	d.name = name.empty() ? ip + ":" + std::to_string(port) : name;
	d.manufacturer = "OBS";
	d.location = "vcast://" + ip + ":" + std::to_string(port);
	d.udn = "vcast:" + ip + ":" + std::to_string(port);
	d.control_url = d.location;
	return d;
}

bool is_local_ip(const std::string &ip, const std::vector<LocalInterface> &locals)
{
	if (ip.rfind("127.", 0) == 0)
		return true;
	for (auto &l : locals)
		if (l.ip == ip)
			return true;
	return false;
}

std::string broadcast_24(const std::string &ip)
{
	size_t dot = ip.rfind('.');
	return dot == std::string::npos ? std::string() : ip.substr(0, dot) + ".255";
}

void put_header(std::vector<uint8_t> &out, uint8_t type, size_t length, int64_t pts)
{
	out.push_back(type);
	for (int i = 3; i >= 0; i--)
		out.push_back((uint8_t)((length >> (i * 8)) & 0xFF));
	for (int i = 7; i >= 0; i--)
		out.push_back((uint8_t)(((uint64_t)pts >> (i * 8)) & 0xFF));
}

std::vector<uint8_t> make_frame(uint8_t type, const uint8_t *data, size_t size, int64_t pts)
{
	std::vector<uint8_t> out;
	out.reserve(13 + size);
	put_header(out, type, size, pts);
	if (size)
		out.insert(out.end(), data, data + size);
	return out;
}

std::vector<uint8_t> make_frame(uint8_t type, const std::vector<uint8_t> &payload, int64_t pts = 0)
{
	return make_frame(type, payload.data(), payload.size(), pts);
}

const char *os_name()
{
#if defined(_WIN32)
	return "Windows";
#elif defined(__APPLE__)
	return "macOS";
#else
	return "Linux";
#endif
}

/* Connects and does the "VCAST/1" handshake. */
vcast_socket_t connect_receiver(const DlnaDevice &device, std::string *error)
{
	vcast_socket_t s = tcp_connect(device.ip, device.vcast_port, 3000, error);
	if (s == VCAST_INVALID_SOCKET)
		return s;
	socket_set_nosigpipe(s);
	socket_set_timeouts(s, 3000, 5000);
	if (!socket_send_all(s, "VCAST/1\n", 8)) {
		if (error)
			*error = "could not talk to " + device.name;
		socket_close(s);
		return VCAST_INVALID_SOCKET;
	}
	std::string line;
	char c = 0;
	while (line.size() < 512) {
		if (wait_readable(s, 3000) <= 0 || recv(s, &c, 1, 0) != 1)
			break;
		if (c == '\n')
			break;
		if (c != '\r')
			line += c;
	}
	if (line.rfind("VCAST/1 OK", 0) != 0) {
		if (error)
			*error = line.rfind("VCAST/1 ERR", 0) == 0
					 ? line.substr(12)
					 : device.name + " did not answer as a Vcast receiver";
		socket_close(s);
		return VCAST_INVALID_SOCKET;
	}
	std::string hello = "{\"device\":\"" + json_escape("OBS on " + vcast_computer_name()) + "\",\"os\":\"" +
			    os_name() + "\",\"app\":\"Vcast " + PLUGIN_VERSION + "\"}";
	auto frame = make_frame(kHello, reinterpret_cast<const uint8_t *>(hello.data()), hello.size(), 0);
	if (!socket_send_all(s, frame.data(), frame.size())) {
		socket_close(s);
		return VCAST_INVALID_SOCKET;
	}
	return s;
}

} // namespace

/* ------------------------------------------------------------------------- */

class ObsLink {
public:
	ObsLink(DlnaDevice device, vcast_socket_t sock) : device_(std::move(device)), sock_(sock)
	{
		thread_ = std::thread(&ObsLink::run, this);
	}

	~ObsLink() { stop(); }

	const DlnaDevice &device() const { return device_; }

	void stop()
	{
		{
			std::lock_guard<std::mutex> lock(mutex_);
			if (!running_)
				return;
			running_ = false;
		}
		cv_.notify_all();
		if (thread_.joinable())
			thread_.join();
	}

	void on_packet(obs_output_t *output, const encoder_packet *packet)
	{
		if (!packet->data || !packet->size || packet->timebase_den <= 0)
			return;
		int64_t pts = packet->pts * 1000000 * packet->timebase_num / packet->timebase_den;

		std::lock_guard<std::mutex> lock(mutex_);
		if (!running_ || !connected_)
			return;
		if (packet->type == OBS_ENCODER_VIDEO) {
			if (queued_ > kMaxQueuedBytes) {
				/* The network can't keep up: start again from the next keyframe. */
				queue_.clear();
				queued_ = 0;
				need_keyframe_ = true;
			}
			if (need_keyframe_) {
				if (!packet->keyframe)
					return;
				push_configs(output);
				need_keyframe_ = false;
			}
			push(make_frame(packet->keyframe ? kVideoKeyframe : kVideoFrame, packet->data, packet->size,
					pts));
		} else if (packet->type == OBS_ENCODER_AUDIO) {
			if (need_keyframe_)
				return;
			push(make_frame(kAudioFrame, packet->data, packet->size, pts));
		}
	}

private:
	/* VIDEO_CONFIG (SPS/PPS) and AUDIO_CONFIG, sent before each (re)start. mutex_ held. */
	void push_configs(obs_output_t *output)
	{
		obs_encoder_t *venc = obs_output_get_video_encoder(output);
		uint8_t *extra = nullptr;
		size_t extra_size = 0;
		if (venc && obs_encoder_get_extra_data(venc, &extra, &extra_size) && extra && extra_size) {
			std::vector<uint8_t> payload{1}; // H.264
			payload.insert(payload.end(), extra, extra + extra_size);
			push(make_frame(kVideoConfig, payload));
		}
		obs_encoder_t *aenc = obs_output_get_audio_encoder(output, 0);
		if (aenc) {
			uint8_t *asc = nullptr;
			size_t asc_size = 0;
			obs_encoder_get_extra_data(aenc, &asc, &asc_size);
			audio_t *audio = obs_encoder_audio(aenc);
			uint32_t rate = obs_encoder_get_sample_rate(aenc);
			uint8_t channels = (uint8_t)(audio ? audio_output_get_channels(audio) : 2);
			std::vector<uint8_t> payload{1,
						     (uint8_t)(rate >> 24),
						     (uint8_t)(rate >> 16),
						     (uint8_t)(rate >> 8),
						     (uint8_t)rate,
						     channels};
			if (asc && asc_size)
				payload.insert(payload.end(), asc, asc + asc_size);
			push(make_frame(kAudioConfig, payload));
		}
	}

	void push(std::vector<uint8_t> &&frame)
	{
		queued_ += frame.size();
		queue_.push_back(std::move(frame));
		cv_.notify_one();
	}

	void run()
	{
		std::unique_lock<std::mutex> lock(mutex_);
		uint64_t lost_since = 0;
		while (running_) {
			if (sock_ == VCAST_INVALID_SOCKET) {
				/* Reconnect (Wi-Fi drop, the other OBS restarted its source...). */
				lock.unlock();
				std::string error;
				vcast_socket_t s = connect_receiver(device_, &error);
				lock.lock();
				if (s != VCAST_INVALID_SOCKET) {
					sock_ = s;
					connected_ = true;
					need_keyframe_ = true;
					obs_log(LOG_INFO, "OBS link: reconnected to %s", device_.name.c_str());
					continue;
				}
				if (!lost_since)
					lost_since = os_gettime_ns();
				cv_.wait_for(lock, std::chrono::milliseconds(kReconnectMs),
					     [this] { return !running_; });
				continue;
			}
			lost_since = 0;

			if (queue_.empty()) {
				if (!cv_.wait_for(lock, std::chrono::seconds(1),
						  [this] { return !running_ || !queue_.empty(); })) {
					queue_.push_back(make_frame(kPing, nullptr, 0, 0));
					queued_ += 13;
				}
				continue;
			}
			std::vector<uint8_t> frame = std::move(queue_.front());
			queue_.pop_front();
			queued_ -= std::min(queued_, frame.size());
			vcast_socket_t s = sock_;
			lock.unlock();
			bool ok = socket_send_all(s, frame.data(), frame.size());
			lock.lock();
			if (!ok) {
				obs_log(LOG_WARNING, "OBS link: lost the connection to %s, reconnecting",
					device_.name.c_str());
				socket_close(sock_);
				sock_ = VCAST_INVALID_SOCKET;
				connected_ = false;
				queue_.clear();
				queued_ = 0;
			}
		}
		if (sock_ != VCAST_INVALID_SOCKET) {
			auto bye = make_frame(kBye, nullptr, 0, 0);
			socket_send_all(sock_, bye.data(), bye.size());
			socket_close(sock_);
			sock_ = VCAST_INVALID_SOCKET;
		}
	}

	DlnaDevice device_;
	vcast_socket_t sock_;
	std::thread thread_;
	std::mutex mutex_;
	std::condition_variable cv_;
	std::deque<std::vector<uint8_t>> queue_;
	size_t queued_ = 0;
	bool running_ = true;
	bool connected_ = true;
	bool need_keyframe_ = true;
};

/* ------------------------------------------------------------------------- */

std::vector<DlnaDevice> obs_receivers_discover(int timeout_ms, const std::string &unicast_ip)
{
	std::vector<DlnaDevice> found;
	vcast_socket_t s = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP);
	socket_no_inherit(s);
	if (s == VCAST_INVALID_SOCKET)
		return found;
	int one = 1;
	setsockopt(s, SOL_SOCKET, SO_BROADCAST, (const char *)&one, sizeof(one));

	std::vector<LocalInterface> locals = local_interfaces();
	std::vector<std::string> targets;
	if (!unicast_ip.empty()) {
		targets.push_back(unicast_ip);
	} else {
		targets = {"255.255.255.255", "127.0.0.1"};
		for (auto &l : locals) {
			std::string b = broadcast_24(l.ip);
			if (!b.empty() && std::find(targets.begin(), targets.end(), b) == targets.end())
				targets.push_back(b);
		}
	}
	for (auto &t : targets) {
		sockaddr_in to{};
		to.sin_family = AF_INET;
		to.sin_port = htons(kDiscoveryPort);
		if (inet_pton(AF_INET, t.c_str(), &to.sin_addr) == 1)
			sendto(s, "VCAST?\n", 7, 0, reinterpret_cast<sockaddr *>(&to), sizeof(to));
	}

	std::vector<uint16_t> own_ports = vcast_receiver_app_ports();
	uint64_t deadline = os_gettime_ns() + (uint64_t)timeout_ms * 1000000ULL;
	while (true) {
		uint64_t now = os_gettime_ns();
		if (now >= deadline)
			break;
		if (wait_readable(s, (int)((deadline - now) / 1000000ULL) + 1) <= 0)
			continue;
		char buf[1024];
		sockaddr_in from{};
		socklen_t from_len = sizeof(from);
		int n = (int)recvfrom(s, buf, sizeof(buf) - 1, 0, reinterpret_cast<sockaddr *>(&from), &from_len);
		if (n < 7 || memcmp(buf, "VCAST!\n", 7) != 0)
			continue;
		std::string json(buf + 7, (size_t)n - 7);
		char ip_buf[INET_ADDRSTRLEN] = {};
		inet_ntop(AF_INET, &from.sin_addr, ip_buf, sizeof(ip_buf));
		std::string ip = ip_buf;
		long port = json_int(json, "port");
		if (port <= 0 || port > 65535)
			continue;
		bool local = is_local_ip(ip, locals);
		/* Our own receivers would show our Program inside itself. */
		if (local && std::find(own_ports.begin(), own_ports.end(), (uint16_t)port) != own_ports.end())
			continue;
		std::string name = json_string(json, "name");
		if (local) {
			/* Another OBS on this computer answers on every address: list it once. */
			ip = "127.0.0.1";
			name += " (this computer)";
		}
		DlnaDevice d = make_device(ip, (uint16_t)port, name);
		bool dup = false;
		for (auto &f : found)
			dup = dup || f.udn == d.udn;
		if (!dup)
			found.push_back(d);
	}
	socket_close(s);
	return found;
}

bool obs_receiver_from_address(const std::string &text, DlnaDevice &device)
{
	std::string host = text;
	uint16_t port = kDefaultStreamPort;
	size_t colon = text.rfind(':');
	if (colon != std::string::npos) {
		host = text.substr(0, colon);
		long p = strtol(text.c_str() + colon + 1, nullptr, 10);
		if (p <= 0 || p > 65535)
			return false;
		port = (uint16_t)p;
	}
	in_addr addr{};
	if (inet_pton(AF_INET, host.c_str(), &addr) != 1)
		return false;
	/* Use the receiver's own name when it answers discovery. */
	for (auto &d : obs_receivers_discover(1000, host)) {
		if (d.vcast_port == port) {
			device = d;
			return true;
		}
	}
	device = make_device(host, port, std::string());
	return true;
}

ObsLinks &ObsLinks::instance()
{
	static ObsLinks links;
	return links;
}

bool ObsLinks::add(const DlnaDevice &device, std::string *error)
{
	{
		std::lock_guard<std::mutex> lock(mutex_);
		for (auto &l : links_)
			if (l->device().udn == device.udn)
				return true;
	}
	vcast_socket_t s = connect_receiver(device, error);
	if (s == VCAST_INVALID_SOCKET)
		return false;
	auto link = std::make_shared<ObsLink>(device, s);
	std::lock_guard<std::mutex> lock(mutex_);
	links_.push_back(link);
	obs_log(LOG_INFO, "OBS link: sending the Program to %s (%s:%u)", device.name.c_str(), device.ip.c_str(),
		device.vcast_port);
	return true;
}

void ObsLinks::remove(const DlnaDevice &device)
{
	std::shared_ptr<ObsLink> link;
	{
		std::lock_guard<std::mutex> lock(mutex_);
		auto it = std::find_if(links_.begin(), links_.end(), [&](const std::shared_ptr<ObsLink> &l) {
			return l->device().udn == device.udn;
		});
		if (it == links_.end())
			return;
		link = *it;
		links_.erase(it);
	}
	link->stop();
	obs_log(LOG_INFO, "OBS link: stopped sending to %s", device.name.c_str());
}

void ObsLinks::remove_all()
{
	std::vector<std::shared_ptr<ObsLink>> links;
	{
		std::lock_guard<std::mutex> lock(mutex_);
		links.swap(links_);
	}
	for (auto &l : links)
		l->stop();
}

void ObsLinks::on_packet(obs_output_t *output, const encoder_packet *packet)
{
	std::lock_guard<std::mutex> lock(mutex_);
	for (auto &l : links_)
		l->on_packet(output, packet);
}

} // namespace vcast
