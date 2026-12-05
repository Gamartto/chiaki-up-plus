// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#ifndef CHIAKI_AUDIOBACKLOG_H
#define CHIAKI_AUDIOBACKLOG_H

#include <stddef.h>
#include <string.h>

#ifdef __cplusplus
extern "C" {
#endif

// A queue that never went below this for a whole window is standing delay, not
// cushion against jitter.
#define CHIAKI_AUDIO_BACKLOG_LIMIT_MS 60
#define CHIAKI_AUDIO_BACKLOG_TARGET_MS 20

/**
 * Finds audio delay that would never drain by itself: producer and consumer run at
 * the same rate, so whatever piles up after a network stall stays queued.
 * Watches the lowest queue level over one second of playback.
 */
typedef struct chiaki_audio_backlog_t
{
	size_t window_consumed;
	size_t window_min;
	int window_started;
} ChiakiAudioBacklog;

static inline void chiaki_audio_backlog_reset(ChiakiAudioBacklog *backlog)
{
	memset(backlog, 0, sizeof(*backlog));
}

/**
 * Call after each read of the playback side.
 *
 * @param queued bytes still waiting
 * @param consumed bytes the playback side just asked for
 * @return bytes of the oldest audio to throw away, a multiple of the sample frame size
 */
static inline size_t chiaki_audio_backlog_update(ChiakiAudioBacklog *backlog,
		size_t queued, size_t consumed, unsigned int rate, unsigned int channels)
{
	size_t frame_size = (size_t)channels * 2; // 16 bit samples
	size_t bytes_per_s = (size_t)rate * frame_size;
	if(!bytes_per_s)
		return 0;
	if(!backlog->window_started || queued < backlog->window_min)
		backlog->window_min = queued;
	backlog->window_started = 1;
	backlog->window_consumed += consumed;
	if(backlog->window_consumed < bytes_per_s)
		return 0;
	size_t lowest = backlog->window_min;
	chiaki_audio_backlog_reset(backlog);
	if(lowest <= bytes_per_s * CHIAKI_AUDIO_BACKLOG_LIMIT_MS / 1000)
		return 0;
	size_t excess = lowest - bytes_per_s * CHIAKI_AUDIO_BACKLOG_TARGET_MS / 1000;
	return excess - excess % frame_size;
}

#ifdef __cplusplus
}
#endif

#endif // CHIAKI_AUDIOBACKLOG_H
