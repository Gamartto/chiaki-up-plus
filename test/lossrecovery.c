// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#include <munit.h>

#include <chiaki/lossrecovery.h>

static MunitResult test_show_never_acts(const MunitParameter params[], void *user)
{
	ChiakiLossRecovery r;
	chiaki_loss_recovery_init(&r);
	chiaki_loss_recovery_damage(&r, 1000);
	munit_assert_false(chiaki_loss_recovery_should_request(&r, CHIAKI_LOSS_MODE_SHOW, 1000));
	munit_assert_true(chiaki_loss_recovery_should_present(&r, CHIAKI_LOSS_MODE_SHOW, 1000));
	return MUNIT_OK;
}

static MunitResult test_backoff_and_give_up(const MunitParameter params[], void *user)
{
	ChiakiLossRecovery r;
	chiaki_loss_recovery_init(&r);
	chiaki_loss_recovery_damage(&r, 10000);
	// requests at 0, 500 ms, +1 s, +2 s; the interval doubles each time
	uint64_t at[] = { 10000, 11000, 13000, 17000 };
	for(size_t i=0; i<CHIAKI_LOSS_REQUESTS_MAX; i++)
	{
		if(i > 0)
			munit_assert_false(chiaki_loss_recovery_should_request(&r, CHIAKI_LOSS_MODE_REPAIR, at[i - 1] + 100));
		munit_assert_true(chiaki_loss_recovery_should_request(&r, CHIAKI_LOSS_MODE_REPAIR, at[i]));
		chiaki_loss_recovery_requested(&r, at[i]);
	}
	munit_assert_false(chiaki_loss_recovery_should_request(&r, CHIAKI_LOSS_MODE_REPAIR, 30000));
	munit_assert_true(r.unanswered);
	// a console that ignores requests must not freeze the next loss
	chiaki_loss_recovery_damage(&r, 31000);
	munit_assert_true(chiaki_loss_recovery_should_present(&r, CHIAKI_LOSS_MODE_FREEZE, 31000));
	return MUNIT_OK;
}

static MunitResult test_grace_delays_first_request(const MunitParameter params[], void *user)
{
	ChiakiLossRecovery r;
	chiaki_loss_recovery_init(&r);
	r.grace_ms = CHIAKI_LOSS_REPAIR_GRACE_MS;
	chiaki_loss_recovery_damage(&r, 1000);
	munit_assert_false(chiaki_loss_recovery_should_request(&r, CHIAKI_LOSS_MODE_REPAIR, 1000));
	munit_assert_true(chiaki_loss_recovery_should_request(&r, CHIAKI_LOSS_MODE_REPAIR, 1000 + CHIAKI_LOSS_REPAIR_GRACE_MS));
	// repaired within the grace period: no keyframe is ever asked for
	chiaki_loss_recovery_init(&r);
	r.grace_ms = CHIAKI_LOSS_REPAIR_GRACE_MS;
	chiaki_loss_recovery_damage(&r, 1000);
	chiaki_loss_recovery_keyframe(&r, 1050);
	munit_assert_false(chiaki_loss_recovery_should_request(&r, CHIAKI_LOSS_MODE_REPAIR, 2000));
	return MUNIT_OK;
}

static MunitResult test_freeze_until_keyframe_or_timeout(const MunitParameter params[], void *user)
{
	ChiakiLossRecovery r;
	chiaki_loss_recovery_init(&r);
	chiaki_loss_recovery_damage(&r, 1000);
	munit_assert_false(chiaki_loss_recovery_should_present(&r, CHIAKI_LOSS_MODE_FREEZE, 1100));
	// further losses do not extend the freeze
	chiaki_loss_recovery_damage(&r, 2000);
	munit_assert_true(chiaki_loss_recovery_should_present(&r, CHIAKI_LOSS_MODE_FREEZE, 1000 + CHIAKI_LOSS_FREEZE_MAX_MS));
	chiaki_loss_recovery_keyframe(&r, 2600);
	munit_assert_false(r.damaged);
	munit_assert_true(chiaki_loss_recovery_should_present(&r, CHIAKI_LOSS_MODE_FREEZE, 2601));
	return MUNIT_OK;
}

static MunitResult test_calm_link_resets_interval(const MunitParameter params[], void *user)
{
	ChiakiLossRecovery r;
	chiaki_loss_recovery_init(&r);
	for(uint64_t t=1000; t<4000; t+=1000)
	{
		chiaki_loss_recovery_damage(&r, t);
		if(chiaki_loss_recovery_should_request(&r, CHIAKI_LOSS_MODE_REPAIR, t))
			chiaki_loss_recovery_requested(&r, t);
		chiaki_loss_recovery_keyframe(&r, t + 100);
	}
	munit_assert_uint64(r.interval_ms, >, CHIAKI_LOSS_REQUEST_INTERVAL_MIN_MS);
	chiaki_loss_recovery_damage(&r, 20000);
	munit_assert_uint64(r.interval_ms, ==, CHIAKI_LOSS_REQUEST_INTERVAL_MIN_MS);
	return MUNIT_OK;
}

MunitTest tests_loss_recovery[] = {
	{ "/grace", test_grace_delays_first_request, NULL, NULL, MUNIT_TEST_OPTION_NONE, NULL },
	{ "/show_never_acts", test_show_never_acts, NULL, NULL, MUNIT_TEST_OPTION_NONE, NULL },
	{ "/backoff_and_give_up", test_backoff_and_give_up, NULL, NULL, MUNIT_TEST_OPTION_NONE, NULL },
	{ "/freeze", test_freeze_until_keyframe_or_timeout, NULL, NULL, MUNIT_TEST_OPTION_NONE, NULL },
	{ "/calm_link", test_calm_link_resets_interval, NULL, NULL, MUNIT_TEST_OPTION_NONE, NULL },
	{ NULL, NULL, NULL, NULL, MUNIT_TEST_OPTION_NONE, NULL }
};
