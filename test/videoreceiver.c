// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

// The whole receive path for video: packets in, and what reaches the decoder and the console.

#include <munit.h>

#include <chiaki/videoreceiver.h>
#include <chiaki/session.h>
#include <chiaki/time.h>

#include <stdlib.h>
#include <string.h>

#include "test_log.h"

// H.264 parameter sets and delta frames from chiaki-ng's console samples.
static const uint8_t sample_header[] = {
	0x00, 0x00, 0x00, 0x01, 0x67, 0x4d, 0x40, 0x32, 0x91, 0x8a, 0x01, 0xe0, 0x08, 0x9f, 0x97, 0x01,
	0x6a, 0x02, 0x02, 0x02, 0x80, 0x00, 0x03, 0xe9, 0x00, 0x01, 0xd4, 0xc0, 0x44, 0xd0, 0xf1, 0xf1,
	0x50, 0x00, 0x00, 0x00, 0x01, 0x68, 0xee, 0x3c, 0x80,
};
// built on the frame right before it
static const uint8_t delta[] = {
	0x00, 0x00, 0x00, 0x01, 0x41, 0x9a, 0x04, 0x44, 0x3f, 0x41, 0x5b, 0xf4, 0x65, 0xb4, 0x3e, 0x1a,
	0xd3, 0xa0, 0x28, 0x1f, 0x83, 0x63, 0x0e, 0xc2, 0xfc, 0x9d, 0x7a, 0xc7, 0xc4, 0x7d, 0xf9, 0x18,
};
// reaches 5 frames further back
static const uint8_t delta_back_5[] = {
	0x00, 0x00, 0x00, 0x01, 0x41, 0x9b, 0xfd, 0x98, 0x89, 0xdf, 0x00, 0x03, 0x24, 0x60, 0x47, 0x1a,
	0x90, 0x10, 0xb3, 0x2c, 0x4e, 0x45, 0xfc, 0xff, 0x45, 0x24, 0x8c, 0x79, 0xec, 0x12, 0xe5, 0x9b,
};
static const uint8_t keyframe[] = {
	0x00, 0x00, 0x00, 0x01, 0x65, 0x88, 0x84, 0x00, 0x33, 0xff, 0xfe, 0xf6, 0xf0, 0xfe, 0x05, 0x36,
	0x56, 0x04, 0x50, 0x96, 0x7b, 0x3f, 0x53, 0xe1, 0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77, 0x88,
};

// not a slice, so nothing can be told about what it builds on
static const uint8_t unreadable[32] = { 0x00, 0x00, 0x00, 0x01, 0x06, 0x05, 0x01, 0x80 };

typedef struct
{
	ChiakiSession *session;
	ChiakiVideoReceiver receiver;
	unsigned int shown;
	bool decoder_refuses;
	unsigned int reports;
	ChiakiSeqNum16 report_start, report_end;
	unsigned int requests;
	unsigned int headers;
} Harness;

static bool on_sample(uint8_t *buf, size_t buf_size, void *user)
{
	Harness *h = user;
	if(buf_size == sizeof(sample_header) && !memcmp(buf, sample_header, buf_size))
	{
		h->headers++;
		return true;
	}
	if(h->decoder_refuses)
		return false;
	h->shown++;
	return true;
}

static void on_report(void *user, ChiakiSeqNum16 start, ChiakiSeqNum16 end)
{
	Harness *h = user;
	h->reports++;
	h->report_start = start;
	h->report_end = end;
}

static ChiakiErrorCode on_request(void *user)
{
	((Harness *)user)->requests++;
	return CHIAKI_ERR_SUCCESS;
}

static Harness *harness_new(ChiakiLossMode mode)
{
	Harness *h = calloc(1, sizeof(Harness));
	h->session = calloc(1, sizeof(ChiakiSession));
	h->session->log = get_test_log();
	h->session->video_sample_cb = on_sample;
	h->session->video_sample_cb_user = h;
	chiaki_video_receiver_init(&h->receiver, h->session, NULL);
	h->receiver.console.report_corrupt = on_report;
	h->receiver.console.request_keyframe = on_request;
	h->receiver.console.user = h;
	chiaki_video_receiver_set_loss_mode(&h->receiver, mode);
	ChiakiVideoProfile profile = { 0 };
	profile.width = 1920;
	profile.height = 1080;
	profile.header_sz = sizeof(sample_header);
	profile.header = malloc(sizeof(sample_header));
	memcpy(profile.header, sample_header, sizeof(sample_header));
	chiaki_video_receiver_stream_info(&h->receiver, &profile, 1);
	return h;
}

static void harness_free(Harness *h)
{
	chiaki_video_receiver_fini(&h->receiver);
	free(h->session);
	free(h);
}

// One unit of a frame. A frame of more units than are sent cannot be repaired.
static void send_unit(Harness *h, ChiakiSeqNum16 frame, const uint8_t *nal, unsigned int units)
{
	uint8_t payload[2 + 32] = { 0 };
	memcpy(payload + 2, nal, 32);
	ChiakiTakionAVPacket packet = { 0 };
	packet.is_video = true;
	packet.frame_index = frame;
	packet.units_in_frame_total = (uint16_t)units;
	packet.data = payload;
	packet.data_size = sizeof(payload);
	chiaki_video_receiver_av_packet(&h->receiver, &packet);
}

static void send_frame(Harness *h, ChiakiSeqNum16 frame, const uint8_t *nal)
{
	send_unit(h, frame, nal, 1);
}

static MunitResult test_clean_stream(const MunitParameter params[], void *user)
{
	Harness *h = harness_new(CHIAKI_LOSS_MODE_FREEZE);
	send_frame(h, 1, keyframe);
	for(ChiakiSeqNum16 i=2; i<40; i++)
		send_frame(h, i, delta);
	munit_assert_uint(h->shown, ==, 39);
	munit_assert_uint(h->reports, ==, 0);
	munit_assert_uint(h->requests, ==, 0);
	munit_assert_uint(h->receiver.refs_missing, ==, 0);
	harness_free(h);
	return MUNIT_OK;
}

static MunitResult test_freeze_until_the_console_repairs(const MunitParameter params[], void *user)
{
	Harness *h = harness_new(CHIAKI_LOSS_MODE_FREEZE);
	send_frame(h, 1, keyframe);
	send_frame(h, 2, delta);
	// 3 is lost; everything built on it is held back and reported
	send_frame(h, 4, delta);
	munit_assert_uint(h->shown, ==, 2);
	munit_assert_uint(h->report_start, ==, 3);
	munit_assert_uint(h->report_end, ==, 3);
	for(ChiakiSeqNum16 i=5; i<8; i++)
		send_frame(h, i, delta);
	munit_assert_uint(h->shown, ==, 2);
	munit_assert_uint(h->report_start, ==, 3);
	munit_assert_uint(h->report_end, ==, 6);
	// the console answers with a frame built on frame 2
	send_frame(h, 8, delta_back_5);
	send_frame(h, 9, delta);
	munit_assert_uint(h->shown, ==, 4);
	munit_assert_uint(h->receiver.refs_recovered, ==, 1);
	unsigned int reports = h->reports;
	send_frame(h, 10, delta);
	munit_assert_uint(h->reports, ==, reports);
	munit_assert_uint(h->requests, ==, 0);
	harness_free(h);
	return MUNIT_OK;
}

// Frames whose references cannot be read are held back too, and the console must
// hear that the decoder never got them.
static MunitResult test_freeze_reports_held_frames(const MunitParameter params[], void *user)
{
	Harness *h = harness_new(CHIAKI_LOSS_MODE_FREEZE);
	send_frame(h, 1, keyframe);
	// 2 is lost
	send_frame(h, 3, unreadable);
	send_frame(h, 4, unreadable);
	send_frame(h, 5, unreadable);
	munit_assert_uint(h->shown, ==, 1);
	munit_assert_uint(h->receiver.frames_held, ==, 3);
	munit_assert_uint(h->receiver.frame_gaps, ==, 1);
	munit_assert_uint(h->report_start, ==, 2);
	munit_assert_uint(h->report_end, ==, 4);
	send_frame(h, 6, keyframe);
	unsigned int reports = h->reports;
	// The keyframe's own arrival still covers what was held before it.
	munit_assert_uint(h->report_end, ==, 5);
	send_frame(h, 7, delta);
	munit_assert_uint(h->reports, ==, reports);
	munit_assert_uint(h->shown, ==, 3);
	harness_free(h);
	return MUNIT_OK;
}

static MunitResult test_debug_snapshot(const MunitParameter params[], void *user)
{
	Harness *h = harness_new(CHIAKI_LOSS_MODE_REPAIR);
	send_frame(h, 1, keyframe);
	send_frame(h, 3, delta);
	send_frame(h, 2, delta); // late
	ChiakiVideoReceiverDebug debug;
	chiaki_video_receiver_get_debug(&h->receiver, &debug);
	munit_assert_uint(debug.keyframes_seen, ==, 1);
	munit_assert_uint(debug.frame_gaps, ==, 1);
	munit_assert_uint(debug.refs_missing, ==, 1);
	munit_assert_uint(debug.packets_late, ==, 1);
	harness_free(h);
	return MUNIT_OK;
}

static MunitResult test_repair_asks_for_a_keyframe_after_the_grace(const MunitParameter params[], void *user)
{
	Harness *h = harness_new(CHIAKI_LOSS_MODE_REPAIR);
	send_frame(h, 1, keyframe);
	send_frame(h, 3, delta);
	munit_assert_uint(h->shown, ==, 2); // repair never holds frames back
	munit_assert_uint(h->requests, ==, 0);
	uint64_t start = chiaki_time_now_monotonic_ms();
	while(chiaki_time_now_monotonic_ms() - start <= CHIAKI_LOSS_REPAIR_GRACE_MS)
		;
	send_frame(h, 4, delta);
	munit_assert_uint(h->requests, ==, 1);
	send_frame(h, 5, delta);
	munit_assert_uint(h->requests, ==, 1);
	send_frame(h, 6, keyframe);
	send_frame(h, 7, delta);
	munit_assert_uint(h->receiver.idr_recovered, ==, 1);
	munit_assert_false(h->receiver.recovery.damaged);
	harness_free(h);
	return MUNIT_OK;
}

static MunitResult test_show_only_reports(const MunitParameter params[], void *user)
{
	Harness *h = harness_new(CHIAKI_LOSS_MODE_SHOW);
	send_frame(h, 1, keyframe);
	for(ChiakiSeqNum16 i=3; i<10; i++)
		send_frame(h, i, delta);
	munit_assert_uint(h->shown, ==, 8);
	munit_assert_uint(h->reports, ==, 7);
	munit_assert_uint(h->requests, ==, 0);
	harness_free(h);
	return MUNIT_OK;
}

static MunitResult test_frame_fec_cannot_repair(const MunitParameter params[], void *user)
{
	Harness *h = harness_new(CHIAKI_LOSS_MODE_FREEZE);
	send_frame(h, 1, keyframe);
	send_unit(h, 2, delta, 3); // 1 of 3 units
	send_frame(h, 3, delta);
	munit_assert_uint(h->receiver.fec_failures, ==, 1);
	munit_assert_uint(h->shown, ==, 1);
	munit_assert_uint(h->report_start, ==, 2);
	munit_assert_uint(h->report_end, ==, 2);
	harness_free(h);
	return MUNIT_OK;
}

static MunitResult test_decoder_refusal_is_a_loss(const MunitParameter params[], void *user)
{
	Harness *h = harness_new(CHIAKI_LOSS_MODE_FREEZE);
	send_frame(h, 1, keyframe);
	h->decoder_refuses = true;
	send_frame(h, 2, delta);
	h->decoder_refuses = false;
	send_frame(h, 3, delta);
	munit_assert_uint(h->shown, ==, 1);
	munit_assert_uint(h->report_start, ==, 2);
	harness_free(h);
	return MUNIT_OK;
}

static MunitResult test_late_and_impossible_packets(const MunitParameter params[], void *user)
{
	Harness *h = harness_new(CHIAKI_LOSS_MODE_REPAIR);
	send_frame(h, 1, keyframe);
	send_frame(h, 2, delta);
	send_frame(h, 1, keyframe);
	munit_assert_uint(h->receiver.packets_late, ==, 1);
	// A frame claiming more units than are supported must not leave the receiver
	// writing into buffers sized for another one.
	send_unit(h, 3, delta, 1000);
	send_unit(h, 3, delta, 1000);
	send_frame(h, 4, keyframe);
	munit_assert_uint(h->shown, ==, 3);
	harness_free(h);
	return MUNIT_OK;
}

// After the decoder refused a frame (it may be a brand new decoder), the stream header
// goes out again right before the next keyframe, once.
static MunitResult test_header_resent_after_refusal(const MunitParameter params[], void *user)
{
	Harness *h = harness_new(CHIAKI_LOSS_MODE_REPAIR);
	send_frame(h, 1, keyframe);
	unsigned int headers_at_start = h->headers;
	munit_assert_uint(headers_at_start, ==, 1);
	h->decoder_refuses = true;
	send_frame(h, 2, delta);
	h->decoder_refuses = false;
	send_frame(h, 3, delta);
	munit_assert_uint(h->headers, ==, headers_at_start);
	send_frame(h, 4, keyframe);
	munit_assert_uint(h->headers, ==, headers_at_start + 1);
	send_frame(h, 5, keyframe);
	munit_assert_uint(h->headers, ==, headers_at_start + 1);
	harness_free(h);
	return MUNIT_OK;
}

#define TEST(name, fn) { name, fn, NULL, NULL, MUNIT_TEST_OPTION_NONE, NULL }

MunitTest tests_video_receiver[] = {
	TEST("/clean_stream", test_clean_stream),
	TEST("/freeze_until_repaired", test_freeze_until_the_console_repairs),
	TEST("/freeze_reports_held", test_freeze_reports_held_frames),
	TEST("/debug_snapshot", test_debug_snapshot),
	TEST("/repair_grace", test_repair_asks_for_a_keyframe_after_the_grace),
	TEST("/show_only_reports", test_show_only_reports),
	TEST("/fec_failure", test_frame_fec_cannot_repair),
	TEST("/decoder_refusal", test_decoder_refusal_is_a_loss),
	TEST("/header_resent_after_refusal", test_header_resent_after_refusal),
	TEST("/late_and_impossible", test_late_and_impossible_packets),
	{ NULL, NULL, NULL, NULL, MUNIT_TEST_OPTION_NONE, NULL }
};
