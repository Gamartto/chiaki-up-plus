// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#ifndef CHIAKI_LOSSRECOVERY_H
#define CHIAKI_LOSSRECOVERY_H

#include "common.h"

#include <stdbool.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/**
 * What the video receiver does once packet loss has damaged the picture.
 */
typedef enum chiaki_loss_mode_t
{
	CHIAKI_LOSS_MODE_SHOW = 0,   // decode everything and wait for the console (artefacts)
	CHIAKI_LOSS_MODE_REPAIR = 1, // decode everything and ask for a keyframe, with backoff
	CHIAKI_LOSS_MODE_FREEZE = 2  // hold the last good picture while asking for a keyframe
} ChiakiLossMode;

#define CHIAKI_LOSS_REQUEST_INTERVAL_MIN_MS 500
#define CHIAKI_LOSS_REQUEST_INTERVAL_MAX_MS 4000
// Requests sent for one damaged stretch before concluding no keyframe is coming.
#define CHIAKI_LOSS_REQUESTS_MAX 4
// Longest time the picture is held. A repair took about 1.1 s on a PS5.
#define CHIAKI_LOSS_FREEZE_MAX_MS 1500
// A link that stayed clean this long gets the short interval again.
#define CHIAKI_LOSS_CALM_MS 3000
// When references can be followed, the console gets this long to send a delta frame
// built on one that did arrive before a much larger keyframe is asked for.
#define CHIAKI_LOSS_REPAIR_GRACE_MS 150

/**
 * Decision logic only: no I/O and no clock of its own, so it can be tested.
 */
typedef struct chiaki_loss_recovery_t
{
	bool damaged;
	uint64_t damaged_since_ms;
	bool requested_once;
	uint64_t last_request_ms;
	unsigned int requests_pending; // sent for the current damaged stretch
	uint64_t interval_ms;
	uint64_t grace_ms; // how long a damaged stretch lasts before the first request
	bool recovered_once;
	uint64_t recovered_ms;
	// Set when a stretch ran out of requests without a keyframe: holding the
	// picture is pointless until the console proves it sends them.
	bool unanswered;
} ChiakiLossRecovery;

CHIAKI_EXPORT void chiaki_loss_recovery_init(ChiakiLossRecovery *recovery);
CHIAKI_EXPORT void chiaki_loss_recovery_damage(ChiakiLossRecovery *recovery, uint64_t now_ms);
/** The picture is whole again: a keyframe, or a delta frame built only on intact ones. */
CHIAKI_EXPORT void chiaki_loss_recovery_keyframe(ChiakiLossRecovery *recovery, uint64_t now_ms);
CHIAKI_EXPORT bool chiaki_loss_recovery_should_request(ChiakiLossRecovery *recovery, ChiakiLossMode mode, uint64_t now_ms);
CHIAKI_EXPORT void chiaki_loss_recovery_requested(ChiakiLossRecovery *recovery, uint64_t now_ms);
/** @return false if the current delta frame must be withheld from the decoder */
CHIAKI_EXPORT bool chiaki_loss_recovery_should_present(ChiakiLossRecovery *recovery, ChiakiLossMode mode, uint64_t now_ms);

#ifdef __cplusplus
}
#endif

#endif // CHIAKI_LOSSRECOVERY_H
