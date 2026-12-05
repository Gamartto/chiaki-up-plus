// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#include <chiaki/lossrecovery.h>

#include <string.h>

CHIAKI_EXPORT void chiaki_loss_recovery_init(ChiakiLossRecovery *recovery)
{
	memset(recovery, 0, sizeof(*recovery));
	recovery->interval_ms = CHIAKI_LOSS_REQUEST_INTERVAL_MIN_MS;
}

CHIAKI_EXPORT void chiaki_loss_recovery_damage(ChiakiLossRecovery *recovery, uint64_t now_ms)
{
	if(recovery->damaged)
		return;
	recovery->damaged = true;
	recovery->damaged_since_ms = now_ms;
	recovery->requests_pending = 0;
	// Losses in quick succession keep the longer interval: keyframes are large,
	// and asking eagerly on a congested link feeds the congestion.
	if(recovery->recovered_once && now_ms - recovery->recovered_ms >= CHIAKI_LOSS_CALM_MS)
		recovery->interval_ms = CHIAKI_LOSS_REQUEST_INTERVAL_MIN_MS;
}

CHIAKI_EXPORT void chiaki_loss_recovery_keyframe(ChiakiLossRecovery *recovery, uint64_t now_ms)
{
	recovery->unanswered = false;
	if(!recovery->damaged)
		return;
	recovery->damaged = false;
	recovery->requests_pending = 0;
	recovery->recovered_once = true;
	recovery->recovered_ms = now_ms;
}

CHIAKI_EXPORT bool chiaki_loss_recovery_should_request(ChiakiLossRecovery *recovery, ChiakiLossMode mode, uint64_t now_ms)
{
	if(mode == CHIAKI_LOSS_MODE_SHOW || !recovery->damaged)
		return false;
	if(recovery->requests_pending == 0 && now_ms - recovery->damaged_since_ms < recovery->grace_ms)
		return false;
	if(recovery->requested_once && now_ms - recovery->last_request_ms < recovery->interval_ms)
		return false;
	if(recovery->requests_pending >= CHIAKI_LOSS_REQUESTS_MAX)
	{
		// Give up on this stretch. The next loss starts a new one.
		recovery->unanswered = true;
		recovery->damaged = false;
		return false;
	}
	return true;
}

CHIAKI_EXPORT void chiaki_loss_recovery_requested(ChiakiLossRecovery *recovery, uint64_t now_ms)
{
	if(recovery->requested_once && (recovery->requests_pending > 0
			|| now_ms - recovery->last_request_ms < CHIAKI_LOSS_CALM_MS))
	{
		recovery->interval_ms *= 2;
		if(recovery->interval_ms > CHIAKI_LOSS_REQUEST_INTERVAL_MAX_MS)
			recovery->interval_ms = CHIAKI_LOSS_REQUEST_INTERVAL_MAX_MS;
	}
	recovery->requested_once = true;
	recovery->last_request_ms = now_ms;
	recovery->requests_pending++;
}

CHIAKI_EXPORT bool chiaki_loss_recovery_should_present(ChiakiLossRecovery *recovery, ChiakiLossMode mode, uint64_t now_ms)
{
	if(mode != CHIAKI_LOSS_MODE_FREEZE || !recovery->damaged || recovery->unanswered)
		return true;
	return now_ms - recovery->damaged_since_ms >= CHIAKI_LOSS_FREEZE_MAX_MS;
}
