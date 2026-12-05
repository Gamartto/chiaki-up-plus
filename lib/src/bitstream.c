// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

// Which header fields to read follows chiaki-ng (https://github.com/streetpea/chiaki-ng,
// lib/src/bitstream.c). This client only reads them and never edits a frame.

#include <chiaki/bitstream.h>

#include <string.h>

// How far into the buffer the first start code may be.
#define STARTCODE_SEARCH_MAX 64

// Reads the bits of one NAL unit, dropping emulation prevention bytes. Never reads
// past the buffer: a frame is network data, and running out just sets overrun.
typedef struct
{
	const uint8_t *data;
	size_t size;
	size_t pos;
	unsigned zeros;
	unsigned bits_left; // unread bits of cur
	uint8_t cur;
	bool overrun;
} BitReader;

static bool reader_init(BitReader *r, const uint8_t *data, size_t size)
{
	memset(r, 0, sizeof(*r));
	r->data = data;
	r->size = size;
	for(size_t i=0; i + 3 <= size && i < STARTCODE_SEARCH_MAX; i++)
	{
		if(data[i] == 0 && data[i + 1] == 0 && data[i + 2] == 1)
		{
			r->pos = i + 3;
			return true;
		}
	}
	return false;
}

static uint32_t read_bit(BitReader *r)
{
	if(!r->bits_left)
	{
		if(r->zeros >= 2 && r->pos < r->size && r->data[r->pos] == 3)
		{
			r->pos++;
			r->zeros = 0;
		}
		if(r->pos >= r->size)
		{
			r->overrun = true;
			return 0;
		}
		r->cur = r->data[r->pos++];
		r->zeros = r->cur ? 0 : r->zeros + 1;
		r->bits_left = 8;
	}
	return (r->cur >> --r->bits_left) & 1;
}

static uint32_t read_bits(BitReader *r, unsigned n)
{
	uint32_t v = 0;
	while(n--)
		v = (v << 1) | read_bit(r);
	return v;
}

// Exponential Golomb
static uint32_t read_ue(BitReader *r)
{
	unsigned zeros = 0;
	while(!read_bit(r))
	{
		if(r->overrun || ++zeros > 31)
		{
			r->overrun = true;
			return 0;
		}
	}
	return (uint32_t)((1u << zeros) - 1) + read_bits(r, zeros);
}

static bool header_h264(ChiakiBitstream *bitstream, const uint8_t *data, size_t size)
{
	BitReader r;
	if(!reader_init(&r, data, size))
		return false;

	read_bits(&r, 3); // forbidden_zero_bit, nal_ref_idc
	if(read_bits(&r, 5) != 7) // SPS
		return false;

	uint32_t profile_idc = read_bits(&r, 8);
	read_bits(&r, 16); // constraint flags, level_idc
	read_ue(&r); // seq_parameter_set_id

	if(profile_idc == 100 || profile_idc == 110 ||
		profile_idc == 122 || profile_idc == 244 || profile_idc == 44 ||
		profile_idc == 83 || profile_idc == 86 || profile_idc == 118 ||
		profile_idc == 128 || profile_idc == 138 || profile_idc == 139 ||
		profile_idc == 134 || profile_idc == 135)
	{
		if(read_ue(&r) == 3) // chroma_format_idc
			read_bit(&r); // separate_colour_plane_flag
		read_ue(&r); // bit_depth_luma_minus8
		read_ue(&r); // bit_depth_chroma_minus8
		read_bit(&r); // qpprime_y_zero_transform_bypass_flag
		if(read_bit(&r)) // seq_scaling_matrix_present_flag
			return false;
	}

	uint32_t v = read_ue(&r); // log2_max_frame_num_minus4
	if(r.overrun || v > 12)
		return false;
	bitstream->sps.h264.log2_max_frame_num_minus4 = v;
	return true;
}

static bool header_h265(ChiakiBitstream *bitstream, const uint8_t *data, size_t size)
{
	// The SPS follows the VPS, so walk the start codes until it shows up.
	BitReader r;
	size_t offset = 0;
	while(true)
	{
		if(offset >= size || !reader_init(&r, data + offset, size - offset))
			return false;
		read_bit(&r); // forbidden_zero_bit
		uint32_t type = read_bits(&r, 6);
		read_bits(&r, 9); // nuh_layer_id, nuh_temporal_id_plus1
		if(type == 33) // SPS
			break;
		if(type != 32) // VPS
			return false;
		for(offset += r.pos; offset + 3 <= size; offset++)
			if(data[offset] == 0 && data[offset + 1] == 0 && data[offset + 2] == 1)
				break;
	}

	read_bits(&r, 8); // vps id, max_sub_layers_minus1, temporal_id_nesting
	read_bits(&r, 8); // profile space, tier, profile idc
	read_bits(&r, 32); // profile compatibility flags
	read_bits(&r, 4); // source and constraint flags
	read_bits(&r, 32); read_bits(&r, 12); // reserved
	read_bits(&r, 8); // general_level_idc
	read_ue(&r); // sps_seq_parameter_set_id
	if(read_ue(&r) == 3) // chroma_format_idc
		read_bit(&r); // separate_colour_plane_flag
	read_ue(&r); // pic_width_in_luma_samples
	read_ue(&r); // pic_height_in_luma_samples
	if(read_bit(&r)) // conformance_window_flag
	{
		for(int i=0; i<4; i++)
			read_ue(&r);
	}
	read_ue(&r); // bit_depth_luma_minus8
	read_ue(&r); // bit_depth_chroma_minus8
	uint32_t v = read_ue(&r); // log2_max_pic_order_cnt_lsb_minus4
	if(r.overrun || v > 12)
		return false;
	bitstream->sps.h265.log2_max_pic_order_cnt_lsb_minus4 = v;
	return true;
}

static bool slice_h264(ChiakiBitstream *bitstream, const uint8_t *data, size_t size, ChiakiBitstreamSlice *slice)
{
	BitReader r;
	if(!reader_init(&r, data, size))
		return false;

	read_bits(&r, 3); // forbidden_zero_bit, nal_ref_idc
	uint32_t nal_unit_type = read_bits(&r, 5);
	if(nal_unit_type != 1 && nal_unit_type != 5)
		return false;

	read_ue(&r); // first_mb_in_slice
	switch(read_ue(&r))
	{
		case 0:
		case 5:
			slice->slice_type = CHIAKI_BITSTREAM_SLICE_P;
			break;
		case 2:
		case 7:
			slice->slice_type = CHIAKI_BITSTREAM_SLICE_I;
			break;
		default:
			break;
	}

	if(nal_unit_type == 1)
	{
		slice->reference_frame = 0;
		read_ue(&r); // pic_parameter_set_id
		read_bits(&r, bitstream->sps.h264.log2_max_frame_num_minus4 + 4); // frame_num
		if(read_bit(&r)) // num_ref_idx_active_override_flag
			if(read_bit(&r))
				read_ue(&r);
		if(read_bit(&r)) // ref_pic_list_modification_flag_l0
		{
			for(unsigned i=0; i<4; i++)
			{
				uint32_t idc = read_ue(&r); // modification_of_pic_nums_idc
				if(idc == 3)
					return !r.overrun;
				if(idc > 3 || i == 3)
					break;
				uint32_t value = read_ue(&r);
				if(idc == 0)
					slice->reference_frame = value; // abs_diff_pic_num_minus1
			}
			return false;
		}
	}

	return !r.overrun;
}

static bool slice_h265(ChiakiBitstream *bitstream, const uint8_t *data, size_t size, ChiakiBitstreamSlice *slice)
{
	BitReader r;
	if(!reader_init(&r, data, size))
		return false;

	read_bit(&r); // forbidden_zero_bit
	uint32_t nal_unit_type = read_bits(&r, 6);
	read_bits(&r, 9); // nuh_layer_id, nuh_temporal_id_plus1
	if(nal_unit_type != 1 && nal_unit_type != 20)
		return false;

	uint32_t first_slice_segment_in_pic_flag = read_bit(&r);
	if(nal_unit_type == 20)
		read_bit(&r); // no_output_of_prior_pics_flag
	read_ue(&r); // slice_pic_parameter_set_id
	if(!first_slice_segment_in_pic_flag)
		read_ue(&r); // slice_segment_address

	switch(read_ue(&r))
	{
		case 1:
			slice->slice_type = CHIAKI_BITSTREAM_SLICE_P;
			break;
		case 2:
			slice->slice_type = CHIAKI_BITSTREAM_SLICE_I;
			break;
		default:
			break;
	}

	if(nal_unit_type == 1)
	{
		read_bits(&r, bitstream->sps.h265.log2_max_pic_order_cnt_lsb_minus4 + 4); // slice_pic_order_cnt_lsb
		if(!read_bit(&r)) // short_term_ref_pic_set_sps_flag
		{
			uint32_t num_negative_pics = read_ue(&r);
			if(num_negative_pics > 16)
				return false;
			read_ue(&r); // num_positive_pics
			for(uint32_t i=0; i<num_negative_pics; i++)
			{
				read_ue(&r); // delta_poc_s0_minus1
				if(read_bit(&r)) // used_by_curr_pic_s0_flag
				{
					slice->reference_frame = i;
					break;
				}
			}
		}
	}

	return !r.overrun;
}

CHIAKI_EXPORT void chiaki_bitstream_init(ChiakiBitstream *bitstream, ChiakiLog *log, bool h265)
{
	memset(bitstream, 0, sizeof(*bitstream));
	bitstream->log = log;
	bitstream->h265_stream = h265;
}

CHIAKI_EXPORT bool chiaki_bitstream_header(ChiakiBitstream *bitstream, uint8_t *data, unsigned size)
{
	memset(&bitstream->sps, 0, sizeof(bitstream->sps));
	bitstream->valid = size >= 8 && (bitstream->h265_stream
			? header_h265(bitstream, data, size)
			: header_h264(bitstream, data, size));
	return bitstream->valid;
}

CHIAKI_EXPORT bool chiaki_bitstream_slice(ChiakiBitstream *bitstream, uint8_t *data, unsigned size, ChiakiBitstreamSlice *slice)
{
	slice->slice_type = CHIAKI_BITSTREAM_SLICE_UNKNOWN;
	slice->reference_frame = CHIAKI_BITSTREAM_NO_REFERENCE;
	if(!bitstream->valid || size < 8)
		return false;
	return bitstream->h265_stream
			? slice_h265(bitstream, data, size, slice)
			: slice_h264(bitstream, data, size, slice);
}

CHIAKI_EXPORT void chiaki_reference_frames_reset(ChiakiReferenceFrames *refs)
{
	memset(refs, 0, sizeof(*refs));
}

CHIAKI_EXPORT void chiaki_reference_frames_add(ChiakiReferenceFrames *refs, ChiakiSeqNum16 frame)
{
	refs->frames[refs->next] = frame;
	refs->next = (refs->next + 1) % CHIAKI_REFERENCE_FRAMES_MAX;
	if(refs->count < CHIAKI_REFERENCE_FRAMES_MAX)
		refs->count++;
}

CHIAKI_EXPORT bool chiaki_reference_frames_have(const ChiakiReferenceFrames *refs, ChiakiSeqNum16 frame)
{
	for(unsigned i=0; i<refs->count; i++)
		if(refs->frames[i] == frame)
			return true;
	return false;
}

CHIAKI_EXPORT ChiakiReferenceState chiaki_bitstream_check_reference(ChiakiBitstream *bitstream,
		const ChiakiReferenceFrames *refs, ChiakiSeqNum16 frame_index, uint8_t *data, unsigned size)
{
	ChiakiBitstreamSlice slice;
	if(!chiaki_bitstream_slice(bitstream, data, size, &slice))
		return CHIAKI_REFERENCE_UNKNOWN;
	if(slice.slice_type == CHIAKI_BITSTREAM_SLICE_I)
		return CHIAKI_REFERENCE_INTACT;
	if(slice.slice_type != CHIAKI_BITSTREAM_SLICE_P || slice.reference_frame == CHIAKI_BITSTREAM_NO_REFERENCE)
		return CHIAKI_REFERENCE_UNKNOWN;
	// 0 means the frame right before this one.
	ChiakiSeqNum16 wanted = (ChiakiSeqNum16)(frame_index - slice.reference_frame - 1);
	return chiaki_reference_frames_have(refs, wanted) ? CHIAKI_REFERENCE_INTACT : CHIAKI_REFERENCE_MISSING;
}
