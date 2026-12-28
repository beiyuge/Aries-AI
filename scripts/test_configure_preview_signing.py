"""Offline tests for the local importer. No credentials, network or device required."""

import json
import os
from pathlib import Path
import subprocess
import unittest
from unittest.mock import patch

import configure_preview_signing as signing


class SigningConfigurationTest(unittest.TestCase):
    def setUp(self):
        self.pin = "a" * 64
        self.saved_pin = None
        self.rules = []
        self.secrets = {}
        self.environment = False
        self.restricted = True
        self.cli = patch.object(signing, "gh", side_effect=self.run_gh).start()
        self.addCleanup(patch.stopall)

    def run_gh(self, command, *args, data=None, missing_ok=False):
        if command == "secret":
            self.assertEqual(args, ("set", args[1], "--repo", signing.REPO, "--env", signing.ENVIRONMENT))
            self.assertEqual(self.rules, [{"name": signing.BRANCH, "type": "branch"}])
            self.assertEqual(self.saved_pin, self.pin)
            self.secrets[args[1]] = data
            return b""
        self.assertEqual(command, "api")
        path = args[0].removeprefix(f"repos/{signing.REPO}/")
        body = json.loads(data) if data else None
        if path == "environments?per_page=100":
            envs = [{"name": signing.ENVIRONMENT}] if self.environment else []
            answer = {"environments": envs, "total_count": len(envs)}
        elif path == signing.ENV_PATH:
            if body:
                self.assertEqual(args[2], "PUT")
                self.assertTrue(body["deployment_branch_policy"]["custom_branch_policies"])
                self.environment = True
            answer = {"deployment_branch_policy": {"custom_branch_policies": self.restricted}}
        elif path == signing.ENV_PATH + "/deployment-branch-policies":
            if body:
                self.rules.append(body)
            answer = {"total_count": len(self.rules), "branch_policies": self.rules}
        elif path == signing.ENV_PATH + "/secrets?per_page=100":
            answer = {"total_count": len(self.secrets), "secrets": [{"name": k} for k in self.secrets]}
        elif path == "actions/variables":
            self.assertEqual(body["name"], signing.PIN)
            self.assertIsNone(self.saved_pin)
            self.saved_pin = body["value"]
            answer = {}
        elif path == "actions/variables/" + signing.PIN:
            answer = {"value": self.saved_pin} if self.saved_pin else None
        else:
            self.fail(path)
        return json.dumps(answer).encode()

    def test_import_scopes_the_key_and_does_not_replace_it_on_retry(self):
        signing.configure(self.pin, b"fixture", b"wrapper-password")
        signing.configure(self.pin, b"other", b"other")
        self.assertEqual(self.secrets, {signing.KEY: b"fixture", signing.PASSWORD: b"wrapper-password"})

    def test_different_pin_is_rejected_before_writing(self):
        self.saved_pin = "b" * 64
        with self.assertRaises(SystemExit):
            signing.configure(self.pin, b"fixture", b"test")
        self.assertFalse(self.environment)
        self.assertFalse(self.secrets)

    def test_unrestricted_or_shared_environment_is_rejected(self):
        self.environment = True
        for restricted, rules in [(False, []), (True, [{"name": "*", "type": "branch"}]),
                                  (True, [{"name": signing.BRANCH, "type": "tag"}])]:
            self.restricted = restricted
            self.rules = rules
            with self.assertRaises(SystemExit):
                signing.configure(self.pin, b"fixture", b"test")
            self.assertIsNone(self.saved_pin)
            self.assertFalse(self.secrets)

    def test_do_not_overwrite_unidentified_secrets(self):
        self.secrets[signing.KEY] = b"original"
        with self.assertRaises(SystemExit):
            signing.configure(self.pin, b"replacement", b"new")
        self.assertEqual(self.secrets, {signing.KEY: b"original"})


class LocalKeyTest(unittest.TestCase):
    @patch.dict(os.environ, {"GH_DEBUG": "api"})
    @patch("subprocess.run")
    def test_upload_uses_stdin_and_does_not_echo_errors(self, cmd):
        cmd.return_value = subprocess.CompletedProcess([], 1, b"", b"secret-fixture HTTP 403")
        with self.assertRaises(SystemExit) as error:
            signing.gh("secret", "set", signing.KEY, data=b"secret-fixture")
        self.assertNotIn("secret-fixture", str(error.exception))
        self.assertNotIn("secret-fixture", str(cmd.call_args.args))
        self.assertNotIn("GH_DEBUG", cmd.call_args.kwargs["env"])
        self.assertEqual(cmd.call_args.kwargs["input"], b"secret-fixture")

    @patch.object(signing, "keytool")
    def test_only_private_key_entries_are_selectable(self, tool):
        tool.return_value = (b"Alias name: ca\r\nEntry type: trustedCertEntry\r\n"
                             b"Alias name: preview\r\nEntry type: PrivateKeyEntry\r\n")
        self.assertEqual(signing.aliases(Path("fixture.jks"), "test"), ["preview"])
