// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#include <munit.h>

#include <chiaki/audiobacklog.h>

#define RATE 48000
#define CHANNELS 2
#define BYTES_PER_MS 192

// Plays one second in 10 ms reads with the queue at a fixed level.
static size_t play_second(ChiakiAudioBacklog *backlog, size_t queued)
{
	size_t drop = 0;
	for(int i=0; i<100; i++)
		drop += chiaki_audio_backlog_update(backlog, queued, 10 * BYTES_PER_MS, RATE, CHANNELS);
	return drop;
}

static MunitResult test_standing_delay_is_trimmed(const MunitParameter params[], void *user)
{
	ChiakiAudioBacklog backlog;
	chiaki_audio_backlog_reset(&backlog);
	munit_assert_size(play_second(&backlog, 30 * BYTES_PER_MS), ==, 0);
	munit_assert_size(play_second(&backlog, 100 * BYTES_PER_MS), ==, 80 * BYTES_PER_MS);
	return MUNIT_OK;
}

static MunitResult test_a_burst_that_drains_is_left_alone(const MunitParameter params[], void *user)
{
	ChiakiAudioBacklog backlog;
	chiaki_audio_backlog_reset(&backlog);
	size_t drop = 0;
	for(int i=0; i<100; i++)
		drop += chiaki_audio_backlog_update(&backlog, (i == 50 ? 5 : 100) * BYTES_PER_MS, 10 * BYTES_PER_MS, RATE, CHANNELS);
	munit_assert_size(drop, ==, 0);
	munit_assert_size(chiaki_audio_backlog_update(&backlog, 0, 0, 0, 0), ==, 0);
	return MUNIT_OK;
}

MunitTest tests_audio_backlog[] = {
	{ "/standing_delay", test_standing_delay_is_trimmed, NULL, NULL, MUNIT_TEST_OPTION_NONE, NULL },
	{ "/burst", test_a_burst_that_drains_is_left_alone, NULL, NULL, MUNIT_TEST_OPTION_NONE, NULL },
	{ NULL, NULL, NULL, NULL, MUNIT_TEST_OPTION_NONE, NULL }
};
