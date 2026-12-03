import pytest

from aisolate_airlock import sigv4

KEY_ID = "AKIDEXAMPLE"
SECRET = "wJalrXUtnFEMI/K7MDENG+bPxRfiCYEXAMPLEKEY"
AMZ_DATE = "20150830T123600Z"
CREDENTIALS = sigv4.Credentials(KEY_ID, SECRET)
# AWS's example session token (the SigV4 test suite's post-sts-token cases).
TOKEN = ("AQoDYXdzEPT//////////wEXAMPLEtc764bNrC9SAPBSM22wDOk4x4HIZ8j4FZTwdQWLWsKWHGBuFqwAeMicRXmxfpSPfIeoIYRqTflfKD8Y"
         "UuwthAx7mSEI/qkPpKPi/kMcGdQrmGdeehM4IC1NtBmUpp2wUE8phUZampKsburEDy0KPkyQDYwT7WZ0wq5VSXDvp75YU9HFvlRd8Tx6q6fE8YQc"
         "HNVXAkiY9q6d+xo0rKwT38xVqr7ZD0u0iPPkUL64lIZbqBAz+scqKmlzm8FDrypNC9Yjc8fPOLn9FX9KSYvKTr4rvx3iSIlTJabIQwj2ICCR/oL"
         "xBA==")
CONVERSE_BODY = b'{"messages":[{"role":"user","content":[{"text":"Say hello."}]}]}'
BEDROCK = "https://bedrock-runtime.eu-central-1.amazonaws.com"


def _authorization(scope: str, signed_headers: str, signature: str) -> str:
    return (f"AWS4-HMAC-SHA256 Credential={KEY_ID}/20150830/{scope}/aws4_request, "
            f"SignedHeaders={signed_headers}, Signature={signature}")


# AWS's SigV4 test suite (botocore's tests/unit/auth/aws4_testsuite): case, method, URL, headers, body, signed headers, signature.
AWS_EXAMPLES = [
    ("get-vanilla", "GET", "https://example.amazonaws.com/", {}, b"", "host;x-amz-date",
     "5fa00fa31553b73ebf1942676e86291e8372ff2a2260956d9b8aae1d763fbf31"),
    ("post-vanilla", "POST", "https://example.amazonaws.com/", {}, b"", "host;x-amz-date",
     "5da7c1a2acd57cee7505fc6676e4e544621c30862966e37dddb68e92efbe5d6b"),
    ("get-vanilla-query-order-key-case", "GET", "https://example.amazonaws.com/?Param2=value2&Param1=value1", {}, b"",
     "host;x-amz-date", "b97d918cfa904a5beff61c982a1b6f458b799221646efd99d3219ec94cdf2500"),
    ("get-vanilla-utf8-query", "GET", "https://example.amazonaws.com/?ሴ=bar", {}, b"", "host;x-amz-date",
     "2cdec8eed098649ff3a119c94853b13c643bcf08f8b0a1d91e12c9027818dd04"),
    ("post-header-key-sort", "POST", "https://example.amazonaws.com/", {"My-Header1": "value1"}, b"",
     "host;my-header1;x-amz-date", "c5410059b04c1ee005303aed430f6e6645f61f4dc9e1461ec8f8916fdf18852c"),
    ("post-x-www-form-urlencoded", "POST", "https://example.amazonaws.com/",
     {"Content-Type": "application/x-www-form-urlencoded"}, b"Param1=value1", "content-type;host;x-amz-date",
     "ff11897932ad3f4e8b18135d722051e5ac45fc38421b1da7b9d196a0fe09473a"),
]


@pytest.mark.parametrize(("method", "url", "headers", "body", "signed_headers", "signature"),
                         [case[1:] for case in AWS_EXAMPLES], ids=[case[0] for case in AWS_EXAMPLES])
def test_given_an_aws_published_example_when_signed_then_its_authorization(method, url, headers, body, signed_headers,
                                                                           signature):
    # Act
    added = sigv4.sign(method, url, headers, body, CREDENTIALS, "us-east-1", "service", AMZ_DATE)

    # Assert
    assert added == {"X-Amz-Date": AMZ_DATE,
                     "Authorization": _authorization("us-east-1/service", signed_headers, signature)}


def test_given_a_query_already_percent_encoded_when_signed_then_as_its_raw_form():
    # Act: the HTTP client sends get-vanilla-utf8-query's key as %E1%88%B4.
    added = sigv4.sign("GET", "https://example.amazonaws.com/?%E1%88%B4=bar", {}, b"", CREDENTIALS, "us-east-1",
                       "service", AMZ_DATE)

    # Assert
    assert added["Authorization"] == _authorization("us-east-1/service", "host;x-amz-date",
                                                    "2cdec8eed098649ff3a119c94853b13c643bcf08f8b0a1d91e12c9027818dd04")


# Computed with botocore 1.40.0's SigV4Auth and confirmed by a separate stdlib computation. A model id's ':' is %3A
# in the path, which the canonical request encodes again; the Host signed carries a port only when it is not the
# scheme's own, as the HTTP client sends it (the stub's 127.0.0.1:<port>; Bedrock's :443 dropped).
CONVERSE_EXAMPLES = [
    ("model-id-with-colon", f"{BEDROCK}/model/eu.amazon.nova-micro-v1%3A0/converse", CONVERSE_BODY,
     "93ffe2bf9cde4ffe19f62ff682fb5d2a5e9f54441a2969cec182e1366428f1dc"),
    ("plain-model-id", f"{BEDROCK}/model/eu.anthropic.claude-haiku-5-5/converse", CONVERSE_BODY,
     "a7cc8ac2a2276d3ca996f6d62d5fac3fc5c77854d7da37dd53d63efab8ca53a7"),
    ("http-with-a-port", "http://127.0.0.1:8089/model/eu.amazon.nova-micro-v1%3A0/converse", b"{}",
     "e80a857169643f3ff33cd26f0a2e49ce1bd854db2f1d27c38dd11587b4bc4aa3"),
    ("https-with-its-own-port", "https://bedrock-runtime.eu-central-1.amazonaws.com:443/model/x/converse", b"{}",
     "c4d55d176941250bfa430d493f64a46ce6bd8b2e8e4860812cc41723c3b62d6d"),
]


@pytest.mark.parametrize(("url", "body", "signature"), [case[1:] for case in CONVERSE_EXAMPLES],
                         ids=[case[0] for case in CONVERSE_EXAMPLES])
def test_given_a_converse_request_when_signed_then_botocores_authorization(url, body, signature):
    # Act
    added = sigv4.sign("POST", url, {"Content-Type": "application/json"}, body, CREDENTIALS, "eu-central-1",
                       "bedrock", AMZ_DATE)

    # Assert
    assert added == {"X-Amz-Date": AMZ_DATE,
                     "Authorization": _authorization("eu-central-1/bedrock", "content-type;host;x-amz-date", signature)}


def test_given_a_session_token_when_signed_then_it_is_sent_and_signed():
    # Arrange: AWS's post-sts-header-before, whose token is among the signed headers.
    credentials = sigv4.Credentials(KEY_ID, SECRET, TOKEN)

    # Act
    added = sigv4.sign("POST", "https://example.amazonaws.com/", {}, b"", credentials, "us-east-1", "service",
                       AMZ_DATE)

    # Assert
    assert added == {"X-Amz-Date": AMZ_DATE, "X-Amz-Security-Token": TOKEN,
                     "Authorization": _authorization(
                         "us-east-1/service", "host;x-amz-date;x-amz-security-token",
                         "85d96828115b5dc0cfc3bd16ad9e210dd772bbebba041836c64533a82be05ead")}


SHOWN = [
    ("repr", lambda: repr(sigv4.Credentials(KEY_ID, SECRET, TOKEN))),
    ("str", lambda: str(sigv4.Credentials(KEY_ID, SECRET, TOKEN))),
    ("formatted", lambda: f"{sigv4.Credentials(KEY_ID, SECRET, TOKEN)}"),
    ("in-a-list", lambda: repr([sigv4.Credentials(KEY_ID, SECRET, TOKEN)])),
    ("in-an-exception", lambda: str(ValueError(sigv4.Credentials(KEY_ID, SECRET, TOKEN)))),
    ("from-the-source", lambda: repr(sigv4.StaticCredentials(KEY_ID, SECRET).credentials())),
    ("the-source", lambda: repr(sigv4.StaticCredentials(KEY_ID, SECRET))),
    ("the-source-as-str", lambda: str(sigv4.StaticCredentials(KEY_ID, SECRET))),
]


@pytest.mark.parametrize("shown", [case[1] for case in SHOWN], ids=[case[0] for case in SHOWN])
def test_given_credentials_when_shown_then_the_secret_never_is(shown):
    # Act
    text = shown()

    # Assert
    assert KEY_ID in text
    assert SECRET not in text
    assert TOKEN not in text


def test_given_the_pods_pair_when_its_source_is_asked_then_those_credentials_without_a_token():
    # Arrange
    source: sigv4.CredentialsSource = sigv4.StaticCredentials(KEY_ID, SECRET)

    # Act
    credentials = source.credentials()

    # Assert
    assert credentials == sigv4.Credentials(KEY_ID, SECRET, None)
