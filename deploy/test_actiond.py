import base64
import hashlib
import hmac
import os
import time
import unittest

os.environ["EXECUTOR_SHARED_SECRET"] = "unit-test-actiond-secret"
import actiond


class ActiondTokenTest(unittest.TestCase):
    def setUp(self):
        actiond._used_nonces.clear()

    def token(self, nonce, tool, args):
        encoded_tool = base64.urlsafe_b64encode(tool.encode()).decode().rstrip("=")
        claims = "v2.42.7.%d.%s.%s.%s" % (
            int(time.time()) + 60, nonce, encoded_tool, actiond.args_hash(args))
        sig = base64.urlsafe_b64encode(
            hmac.new(actiond.SECRET.encode(), claims.encode(), hashlib.sha256).digest()
        ).decode().rstrip("=")
        return claims + "." + sig

    def test_token_is_bound_to_action_tool_and_arguments(self):
        args = {"serviceName": "nginx"}
        token = self.token("n1", "os.service.restart", args)
        self.assertIsNone(actiond.check_token(
            token, "service.restart", "os.service.restart", args, {"unit": "nginx.service"}))

        wrong_args = {"serviceName": "os-agent-backend"}
        token2 = self.token("n2", "os.service.restart", args)
        self.assertIn("参数", actiond.check_token(
            token2, "service.restart", "os.service.restart", wrong_args,
            {"unit": "os-agent-backend.service"}))

    def test_token_cannot_be_replayed(self):
        args = {"serviceName": "nginx"}
        token = self.token("replay", "os.service.restart", args)
        call = lambda: actiond.check_token(
            token, "service.restart", "os.service.restart", args, {"unit": "nginx.service"})
        self.assertIsNone(call())
        self.assertIn("已被使用", call())


if __name__ == "__main__":
    unittest.main()
