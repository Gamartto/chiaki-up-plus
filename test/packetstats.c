// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#include <munit.h>

#include <chiaki/packetstats.h>

static MunitResult test_gaps_and_duplicates(const MunitParameter params[], void *user)
{
	ChiakiPacketStats stats;
	uint64_t received, lost;
	munit_assert_int(chiaki_packet_stats_init(&stats), ==, CHIAKI_ERR_SUCCESS);

	chiaki_packet_stats_push_seq(&stats, 1);
	chiaki_packet_stats_push_seq(&stats, 2);
	chiaki_packet_stats_push_seq(&stats, 5);
	chiaki_packet_stats_get(&stats, true, &received, &lost);
	munit_assert_uint64(received, ==, 3);
	munit_assert_uint64(lost, ==, 2);

	// a duplicate must not be reported as the whole range being lost
	chiaki_packet_stats_push_seq(&stats, 6);
	chiaki_packet_stats_push_seq(&stats, 6);
	chiaki_packet_stats_get(&stats, true, &received, &lost);
	munit_assert_uint64(received, ==, 2);
	munit_assert_uint64(lost, ==, 0);

	chiaki_packet_stats_fini(&stats);
	return MUNIT_OK;
}

static MunitResult test_wrap(const MunitParameter params[], void *user)
{
	ChiakiPacketStats stats;
	uint64_t received, lost;
	munit_assert_int(chiaki_packet_stats_init(&stats), ==, CHIAKI_ERR_SUCCESS);
	stats.seq_min = stats.seq_max = 0xfffe;
	chiaki_packet_stats_push_seq(&stats, 0xffff);
	chiaki_packet_stats_push_seq(&stats, 1);
	chiaki_packet_stats_get(&stats, true, &received, &lost);
	munit_assert_uint64(received, ==, 2);
	munit_assert_uint64(lost, ==, 1);
	chiaki_packet_stats_fini(&stats);
	return MUNIT_OK;
}

MunitTest tests_packet_stats[] = {
	{ "/gaps_and_duplicates", test_gaps_and_duplicates, NULL, NULL, MUNIT_TEST_OPTION_NONE, NULL },
	{ "/wrap", test_wrap, NULL, NULL, MUNIT_TEST_OPTION_NONE, NULL },
	{ NULL, NULL, NULL, NULL, MUNIT_TEST_OPTION_NONE, NULL }
};
