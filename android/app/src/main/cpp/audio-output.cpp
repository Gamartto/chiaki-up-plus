// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#include "audio-output.h"

#include "circular-buf.hpp"

#include <chiaki/audiobacklog.h>
#include <chiaki/log.h>
#include <chiaki/thread.h>

#include <oboe/Oboe.h>

#include <atomic>
#include <memory>
#include <mutex>

#define BUFFER_CHUNK_SIZE 1024
// Caps how far audio can fall behind: 20 KiB is about 107 ms at 48 kHz stereo.
#define BUFFER_CHUNKS_COUNT 20

using AudioBuffer = CircularBuffer<BUFFER_CHUNKS_COUNT, BUFFER_CHUNK_SIZE>;

// Owned through shared_ptr and handed to Oboe the same way: its error thread
// can still be running while the session is being torn down.
struct AudioOutput:
	public oboe::AudioStreamDataCallback,
	public oboe::AudioStreamErrorCallback,
	public std::enable_shared_from_this<AudioOutput>
{
	ChiakiLog *log = nullptr; // only valid while !stopping
	std::shared_ptr<oboe::AudioStream> stream;
	AudioBuffer buf;
	// Bytes in buf, and the watch on delay that would otherwise never drain.
	std::atomic<size_t> queued{0};
	ChiakiAudioBacklog backlog{};

	// Kept so the stream can be rebuilt after a route change (headphones
	// plugged in or pulled out) without asking the session for new settings.
	int32_t channel_count = 0;
	int32_t sample_rate = 0;
	std::mutex stream_mutex;
	// Guards against a reopen loop if the new stream keeps failing immediately.
	std::atomic<int> reopen_attempts{0};
	// Set while the output is being torn down so a late error callback does not
	// resurrect the stream during shutdown.
	std::atomic<bool> stopping{false};

	oboe::Result Open(bool exclusive);
	void Close();
	void Reopen(oboe::AudioStream *failed);

	oboe::DataCallbackResult onAudioReady(oboe::AudioStream *stream, void *audio_data, int32_t num_frames) override;
	void onErrorAfterClose(oboe::AudioStream *stream, oboe::Result error) override;
};

// stream_mutex must be held, as for Open().
void AudioOutput::Close()
{
	if(!stream)
		return;
	stream->stop();
	stream->close();
	stream.reset();
}

// Opens and starts a stream with the stored channel count and sample rate.
oboe::Result AudioOutput::Open(bool exclusive)
{
	Close();
	// No callback is running here.
	chiaki_audio_backlog_reset(&backlog);

	oboe::AudioStreamBuilder builder;
	builder.setPerformanceMode(oboe::PerformanceMode::LowLatency)
		->setSharingMode(exclusive ? oboe::SharingMode::Exclusive : oboe::SharingMode::Shared)
		->setUsage(oboe::Usage::Game)
		->setFormat(oboe::AudioFormat::I16)
		->setChannelCount(channel_count)
		->setSampleRate(sample_rate)
		->setDataCallback(std::static_pointer_cast<oboe::AudioStreamDataCallback>(shared_from_this()))
		->setErrorCallback(std::static_pointer_cast<oboe::AudioStreamErrorCallback>(shared_from_this()));

	auto result = builder.openStream(stream);
	if(result != oboe::Result::OK)
		return result;

	return stream->requestStart();
}

// Called by Oboe after the stream was closed because of an error, which is what
// happens when the audio route changes (wired headset plugged or unplugged,
// Bluetooth connect, device switch). Without reopening, the session stays silent
// for the rest of the stream.
void AudioOutput::Reopen(oboe::AudioStream *failed)
{
	std::lock_guard<std::mutex> lock(stream_mutex);

	// Nothing to do if the session is ending or the stream was already replaced.
	if(stopping.load() || stream.get() != failed)
		return;

	if(channel_count <= 0 || sample_rate <= 0)
	{
		CHIAKI_LOGE(log, "Audio Output cannot reopen: no settings recorded yet");
		return;
	}

	if(reopen_attempts.fetch_add(1) >= 8)
	{
		CHIAKI_LOGE(log, "Audio Output giving up after repeated reopen failures");
		return;
	}

	auto result = Open(true);
	if(result != oboe::Result::OK)
	{
		CHIAKI_LOGW(log, "Audio Output reopen (exclusive) failed: %s, retrying shared",
			oboe::convertToText(result));
		result = Open(false);
	}

	if(result == oboe::Result::OK)
		CHIAKI_LOGI(log, "Audio Output reopened after device change");
	else
		CHIAKI_LOGE(log, "Audio Output failed to reopen: %s", oboe::convertToText(result));
}

using AudioOutputHandle = std::shared_ptr<AudioOutput>;

static AudioOutput *from_handle(void *audio_output)
{
	return reinterpret_cast<AudioOutputHandle *>(audio_output)->get();
}

extern "C" void *android_chiaki_audio_output_new(ChiakiLog *log)
{
	auto r = new AudioOutputHandle(std::make_shared<AudioOutput>());
	(*r)->log = log;
	return r;
}

extern "C" void android_chiaki_audio_output_free(void *audio_output)
{
	if(!audio_output)
		return;
	auto handle = reinterpret_cast<AudioOutputHandle *>(audio_output);
	{
		std::lock_guard<std::mutex> lock((*handle)->stream_mutex);
		(*handle)->stopping.store(true);
		// Also breaks the cycle between the stream and its callbacks.
		(*handle)->Close();
	}
	delete handle;
}

extern "C" void android_chiaki_audio_output_settings(uint32_t channels, uint32_t rate, void *audio_output)
{
	auto ao = from_handle(audio_output);

	std::lock_guard<std::mutex> lock(ao->stream_mutex);
	ao->channel_count = static_cast<int32_t>(channels);
	ao->sample_rate = static_cast<int32_t>(rate);

	auto result = ao->Open(true);
	if(result == oboe::Result::OK)
	{
		CHIAKI_LOGI(ao->log, "Audio Output opened and started Oboe stream");
		return;
	}

	CHIAKI_LOGW(ao->log, "Audio Output exclusive stream failed: %s, retrying shared",
		oboe::convertToText(result));
	result = ao->Open(false);
	if(result == oboe::Result::OK)
		CHIAKI_LOGI(ao->log, "Audio Output opened and started shared Oboe stream");
	else
		CHIAKI_LOGE(ao->log, "Audio Output failed to open Oboe stream: %s",
			oboe::convertToText(result));
}

extern "C" void android_chiaki_audio_output_frame(int16_t *buf, size_t samples_count, void *audio_output)
{
	auto ao = from_handle(audio_output);

	size_t buf_size = samples_count * sizeof(int16_t);
	// Counted before pushing so the playback side can never take more than is counted.
	ao->queued.fetch_add(buf_size);
	size_t pushed = ao->buf.Push(reinterpret_cast<uint8_t *>(buf), buf_size);
	ao->queued.fetch_sub(buf_size - pushed);
	if(pushed < buf_size)
		CHIAKI_LOGW(ao->log, "Audio Output Buffer Overflow!");
}

oboe::DataCallbackResult AudioOutput::onAudioReady(oboe::AudioStream *stream, void *audio_data, int32_t num_frames)
{
	if(stream->getFormat() != oboe::AudioFormat::I16)
	{
		CHIAKI_LOGE(log, "Oboe stream has invalid format in callback");
		return oboe::DataCallbackResult::Stop;
	}

	reopen_attempts.store(0, std::memory_order_relaxed);

	int32_t bytes_per_frame = stream->getBytesPerFrame();
	size_t buf_size_requested = static_cast<size_t>(bytes_per_frame * num_frames);
	auto out = reinterpret_cast<uint8_t *>(audio_data);

	size_t buf_size_delivered = buf.Pop(out, buf_size_requested);
	size_t waiting = queued.fetch_sub(buf_size_delivered) - buf_size_delivered;

	size_t drop = chiaki_audio_backlog_update(&backlog, waiting, buf_size_requested,
			static_cast<unsigned int>(stream->getSampleRate()), static_cast<unsigned int>(stream->getChannelCount()));
	while(drop > 0)
	{
		uint8_t scratch[BUFFER_CHUNK_SIZE];
		size_t popped = buf.Pop(scratch, drop < sizeof(scratch) ? drop : sizeof(scratch));
		if(!popped)
			break;
		queued.fetch_sub(popped);
		drop -= popped;
	}

	if(buf_size_delivered < buf_size_requested)
	{
		CHIAKI_LOGV(log, "Audio Output Buffer Underflow!");
		memset(out + buf_size_delivered, 0, buf_size_requested - buf_size_delivered);
	}

	return oboe::DataCallbackResult::Continue;
}

void AudioOutput::onErrorAfterClose(oboe::AudioStream *failed, oboe::Result error)
{
	// A route change shows up here with the old stream already closed. Rebuild so
	// audio keeps flowing to whatever device is active now.
	// Nothing logged here: this runs on an Oboe thread that can race with the session
	// freeing the log. Reopen() logs under stream_mutex after checking `stopping`.
	(void)error;
	Reopen(failed);
}
