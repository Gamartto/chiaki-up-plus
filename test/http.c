// SPDX-License-Identifier: LicenseRef-AGPL-3.0-only-OpenSSL

#include <munit.h>

#include <chiaki/http.h>

#ifndef _WIN32
#include <sys/socket.h>
#include <unistd.h>
#include <string.h>
#include <stdlib.h>
#endif
#include <stdio.h>

static char * const response_crlf =
		"HTTP/1.1 200 OK\r\n"
		"Content-type: text/html, text, plain\r\n"
		"Ultimate Ability: Gamer\r\n"
		"\r\n";

static char * const response_lf =
		"HTTP/1.1 200 Ok\n"
		"Content-type: text/html, text, plain\n"
		"Ultimate Ability:Gamer\n";

static void *test_http_response_parse_setup(const MunitParameter params[], void *user)
{
	const char *response = NULL;
	if(strcmp(params[0].value, "crlf") == 0)
		response = response_crlf;
	else if(strcmp(params[0].value, "lf") == 0)
		response = response_lf;
	return response ? strdup(response) : NULL;
}

static void test_http_response_parse_teardown(void *fixture)
{
	free(fixture);
}

static MunitResult test_http_response_parse(const MunitParameter params[], void *fixture)
{
	char *buf = fixture;
	ChiakiHttpResponse parsed_response;
	ChiakiErrorCode err = chiaki_http_response_parse(&parsed_response, buf, strlen(buf));
	munit_assert_int(err, ==, CHIAKI_ERR_SUCCESS);
	munit_assert_int(parsed_response.code, ==, 200);

	ChiakiHttpHeader *header = parsed_response.headers;
	munit_assert_ptr_not_null(header);
	munit_assert_string_equal(header->key, "Ultimate Ability");
	munit_assert_string_equal(header->value, "Gamer");

	header = header->next;
	munit_assert_ptr_not_null(header);
	munit_assert_string_equal(header->key, "Content-type");
	munit_assert_string_equal(header->value, "text/html, text, plain");

	header = header->next;
	munit_assert_ptr_null(header);

	chiaki_http_response_fini(&parsed_response);
	return MUNIT_OK;
}

static char *response_params[] = {
		"crlf", "lf", NULL
};

static MunitParameterEnum params[] = {
		{ "line ending", response_params },
		{ NULL, NULL }
};

#ifndef _WIN32
static MunitResult test_recv_header_stays_in_bounds(const MunitParameter params[], void *user)
{
	// A peer that never ends its header must not make the receiver write past the buffer.
	int fds[2];
	munit_assert_int(socketpair(AF_UNIX, SOCK_STREAM, 0, fds), ==, 0);
	char junk[64];
	memset(junk, 'x', sizeof(junk));
	for(int i=0; i<8; i++)
		munit_assert_int((int)write(fds[1], junk, sizeof(junk)), ==, (int)sizeof(junk));
	char *buf = munit_malloc(100);
	size_t header_size, received_size;
	ChiakiErrorCode err = chiaki_recv_http_header(fds[0], buf, 100, &header_size, &received_size, NULL, 0);
	munit_assert_int(err, ==, CHIAKI_ERR_BUF_TOO_SMALL);
	munit_assert_size(received_size, ==, 100);
	free(buf);
	close(fds[0]);
	close(fds[1]);
	return MUNIT_OK;
}
#endif

MunitTest tests_http[] = {
#ifndef _WIN32
	{ "/recv_header_bounds", test_recv_header_stays_in_bounds, NULL, NULL, MUNIT_TEST_OPTION_NONE, NULL },
#endif
	{
		"/response_parse",
		test_http_response_parse,
		test_http_response_parse_setup,
		test_http_response_parse_teardown,
		MUNIT_TEST_OPTION_NONE,
		params
	},
	{ NULL, NULL, NULL, NULL, MUNIT_TEST_OPTION_NONE, NULL }
};