// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#ifndef CHIAKI_BITSTREAM_H
#define CHIAKI_BITSTREAM_H

#include <stdbool.h>
#include <stdint.h>

#include "common.h"
#include "log.h"
#include "seqnum.h"

#ifdef __cplusplus
extern "C" {
#endif

#define CHIAKI_BITSTREAM_NO_REFERENCE 0xff
#define CHIAKI_REFERENCE_FRAMES_MAX 16

typedef struct chiaki_bitstream_t
{
	ChiakiLog *log;
	bool h265_stream;
	bool valid; // the parameter set was understood, so slices can be read
	union
	{
		struct
		{
			uint32_t log2_max_frame_num_minus4;
		} h264;
		struct
		{
			uint32_t log2_max_pic_order_cnt_lsb_minus4;
		} h265;
	} sps;
} ChiakiBitstream;

typedef enum chiaki_bitstream_slice_type_t
{
	CHIAKI_BITSTREAM_SLICE_UNKNOWN = 0,
	CHIAKI_BITSTREAM_SLICE_I,
	CHIAKI_BITSTREAM_SLICE_P,
} ChiakiBitstreamSliceType;

typedef struct chiaki_bitstream_slice_t
{
	ChiakiBitstreamSliceType slice_type;
	unsigned reference_frame; // frames back from the previous one, or CHIAKI_BITSTREAM_NO_REFERENCE
} ChiakiBitstreamSlice;

/** The last frames that reached the decoder with nothing missing. */
typedef struct chiaki_reference_frames_t
{
	ChiakiSeqNum16 frames[CHIAKI_REFERENCE_FRAMES_MAX];
	unsigned next;
	unsigned count;
} ChiakiReferenceFrames;

typedef enum chiaki_reference_state_t
{
	CHIAKI_REFERENCE_UNKNOWN = 0, // the slice could not be read
	CHIAKI_REFERENCE_INTACT,
	CHIAKI_REFERENCE_MISSING,
} ChiakiReferenceState;

CHIAKI_EXPORT void chiaki_bitstream_init(ChiakiBitstream *bitstream, ChiakiLog *log, bool h265);
CHIAKI_EXPORT bool chiaki_bitstream_header(ChiakiBitstream *bitstream, uint8_t *data, unsigned size);
CHIAKI_EXPORT bool chiaki_bitstream_slice(ChiakiBitstream *bitstream, uint8_t *data, unsigned size, ChiakiBitstreamSlice *slice);

CHIAKI_EXPORT void chiaki_reference_frames_reset(ChiakiReferenceFrames *refs);
CHIAKI_EXPORT void chiaki_reference_frames_add(ChiakiReferenceFrames *refs, ChiakiSeqNum16 frame);
CHIAKI_EXPORT bool chiaki_reference_frames_have(const ChiakiReferenceFrames *refs, ChiakiSeqNum16 frame);

/** Whether the frame a delta frame is built on arrived whole. */
CHIAKI_EXPORT ChiakiReferenceState chiaki_bitstream_check_reference(ChiakiBitstream *bitstream,
		const ChiakiReferenceFrames *refs, ChiakiSeqNum16 frame_index, uint8_t *data, unsigned size);

#ifdef __cplusplus
}
#endif

#endif // CHIAKI_BITSTREAM_H
