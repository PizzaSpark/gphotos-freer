import contextlib
import io
import json
import os
import tempfile
import unittest
from unittest import mock

from gphotos_freer import accounts, auth, cli, menu


def token(email):
    return f"androidId=1&Email={email.replace('@', '%40')}&Token=fake"


class FakePage:
    """Google Photos with some accounts signed in; None = signed out."""
    def __init__(self, emails):
        self.emails, self.url, self.n = emails, "", 0

    def goto(self, url, **_):
        self.n = accounts.url_index(url)
        if self.n >= len(self.emails):
            self.n = 0
        self.url = f"{accounts.HOME}u/{self.n}/" if self.emails[self.n] else "https://accounts.google.com/x"

    def wait_for_function(self, *_, **__):
        pass

    def evaluate(self, _):
        return self.emails[self.n]


class AccountsTest(unittest.TestCase):
    def setUp(self):
        t = tempfile.TemporaryDirectory()
        self.addCleanup(t.cleanup)
        self.base = os.path.join(t.name, "work")
        os.makedirs(self.base)
        out = contextlib.redirect_stdout(io.StringIO())
        out.__enter__()
        self.addCleanup(out.__exit__, None, None, None)
        env = mock.patch.dict(os.environ)
        env.start()
        self.addCleanup(env.stop)
        os.environ.pop("GP_AUTH_DATA", None)

    def put(self, path, text="x"):
        path = os.path.join(self.base, path)
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "w", encoding="utf-8") as f:
            f.write(text)

    def test_moves_old_files_once_without_overwriting(self):
        self.put("gp_auth.txt", token("me@gmail.com"))
        self.put("staged/a/manifest.json", "[]")
        self.put("browser-profile/x")
        self.put("mine.txt")
        self.put("space-scan.json", "old")
        self.put("accounts/me@gmail.com/space-scan.json", "new")
        work = accounts.resolve(self.base)
        self.assertEqual(accounts.email_of(work), "me@gmail.com")
        self.assertTrue(auth.load(work))
        self.assertTrue(os.path.exists(os.path.join(work, "staged", "a", "manifest.json")))
        with open(os.path.join(work, "space-scan.json")) as f:
            self.assertEqual(f.read(), "new")
        for kept in ("browser-profile/x", "mine.txt", "space-scan.json"):
            self.assertTrue(os.path.exists(os.path.join(self.base, kept)))
        self.assertEqual(accounts.profile_dir(work), os.path.join(os.path.abspath(self.base), "browser-profile"))

    def test_choice(self):
        self.assertIsNone(accounts.resolve(self.base))
        accounts._write(self.base, {"seen": ["a@gmail.com", "b@gmail.com"]})
        with self.assertRaises(SystemExit):
            accounts.resolve(self.base)
        accounts.remember(self.base, "b@gmail.com")
        self.assertEqual(accounts.email_of(accounts.resolve(self.base)), "b@gmail.com")
        self.assertEqual(accounts.email_of(accounts.resolve(self.base, "A@gmail.com")), "a@gmail.com")
        for bad in ("../../x", "nope", "a@b/../c.d"):
            with self.assertRaises(SystemExit):
                accounts.folder_for(self.base, bad)

    def test_token_of_another_account_is_not_used(self):
        self.put("accounts/a@gmail.com/gp_auth.txt", token("b@gmail.com"))
        work = accounts.folder_for(self.base, "a@gmail.com")
        self.assertIsNone(auth.load(work))
        self.assertIsNone(auth._save(work, token("b@gmail.com")))
        self.assertTrue(auth._save(work, token("A@gmail.com")))
        self.assertTrue(auth.load(work))

    def test_found_by_email_not_position(self):
        page = FakePage(["a@gmail.com", None, "b.c@gmail.com"])
        self.assertEqual(accounts.find(page), {"a@gmail.com": 0, "b.c@gmail.com": 2})
        self.assertEqual(accounts.open_account(page, accounts.folder_for(self.base, "bc@gmail.com")), 2)
        with mock.patch("sys.stdin.isatty", return_value=False), self.assertRaises(SystemExit):
            accounts.open_account(page, accounts.folder_for(self.base, "gone@gmail.com"))

    def test_links(self):
        for u in ("https://photos.google.com/photo/K", "https://photos.google.com/u/0/photo/K"):
            self.assertEqual(accounts.with_index(u, 1), "https://photos.google.com/u/1/photo/K")

        self.assertEqual(accounts.as_user("https://x/d?a=1", 0), "https://x/d?a=1")
        self.assertEqual(accounts.as_user("https://x/d", 1), "https://x/d?authuser=1")
        self.assertEqual(accounts.as_user("https://x/d?authuser=0&a=1", 2), "https://x/d?a=1&authuser=2")

    def test_command_and_menu_pick(self):
        accounts._write(self.base, {"seen": ["a@gmail.com", "b@gmail.com"]})
        with mock.patch("gphotos_freer.web.scan") as scan:
            cli.main(["scan", "--work", self.base, "--account", "b@gmail.com"])
        self.assertEqual(accounts.email_of(scan.call_args[0][0]), "b@gmail.com")
        with mock.patch("builtins.input", return_value="1"):
            self.assertEqual(accounts.email_of(menu.pick_account(self.base)), "a@gmail.com")
        with open(os.path.join(self.base, "accounts.json")) as f:
            self.assertEqual(json.load(f)["last"], "a@gmail.com")

    def test_browser_token_is_saved_for_its_account(self):
        data = auth._auth_data("new@gmail.com", "0" * 16, "aas_et/x+y=")
        self.assertEqual(accounts.token_email(data), "new@gmail.com")
        with mock.patch("gphotos_freer.auth.browser_sign_in", side_effect=lambda w: 0 if auth._save(w, data) else 2), \
                mock.patch("gphotos_freer.check.check", return_value=0) as check, \
                mock.patch("builtins.input", return_value=""):
            self.assertEqual(menu.setup(self.base), 0)
        work = check.call_args[0][0]
        self.assertEqual(accounts.email_of(work), "new@gmail.com")
        self.assertEqual(auth.load(work), data)

    def test_zip_groups(self):
        from gphotos_freer.web import _zip_groups
        x = lambda n, s: {"name": n, "size": s}
        got = [[i["name"] for i in g] for g in _zip_groups([x("a", 1), x("b", 600), x("c", 1), x("C", 1), x("d", 1)], 3, 100)]
        self.assertEqual(got, [["a"], ["b"], ["c"], ["C", "d"]])

    def test_recovers_when_the_page_reloads_itself(self):
        from gphotos_freer import web
        page = mock.Mock()
        page.evaluate.side_effect = [Exception("ReferenceError: gpf is not defined"), "a@gmail.com", None, "done"]
        work = accounts.folder_for(self.base, "a@gmail.com")
        self.assertEqual(web.call(page, work, "gpf.x()"), "done")
        page.evaluate.side_effect = [Exception("gpf is not defined"), "other@gmail.com"]
        with self.assertRaises(SystemExit):
            web.call(page, work, "gpf.x()")
        page.evaluate.side_effect = Exception("HTTP 500")
        with self.assertRaisesRegex(Exception, "HTTP 500"):
            web.call(page, work, "gpf.x()")

    def test_storage_page(self):
        from gphotos_freer import storage
        row = lambda name, key, label, n: [name, "", [None, None, "x"], [None, None, "storage/management/" + key], [label, n], 3]
        data = json.dumps([[row("Google Drive", "drive", "8.32 GB", 8940174648), row("Gmail", "gmail", "578.63 MB", 606747339)]])
        info = storage.parse(data, "Storage used\n8.89 GB of 400 GB\n")
        self.assertEqual(info, {"used": int(8.89 * 1024 ** 3), "total": 400 * 1024 ** 3, "parts": {"drive": 8940174648, "gmail": 606747339}})
        self.assertEqual(storage.size_text(info["used"]), "8.89 GB")
        self.assertIsNone(storage.parse(None, "Something went wrong"))

    def test_only_an_items_own_good_copy_counts(self):
        from gphotos_freer import web
        item = lambda n: {"file": f"IMG_{n}.jpg", "mediaKey": f"old{n}", "size": 10}
        good = {"name": "IMG_1.jpg", "takesUpSpace": False, "original": True, "size": 10, "taken": 0}
        old = {f"old{n}": {"takesUpSpace": True, "taken": 0} for n in range(1, 9)}
        old["old8"] = {"takesUpSpace": None, "taken": 0}
        new = {"new1": good, "new2": {**good, "takesUpSpace": None}, "new3": {**good, "original": False},
               "new4": {**good, "size": 9}, "new5": {**good, "taken": 9 * 86400000}, "old6": good, "new8": good}
        up = {"IMG_1.jpg": "new1", "IMG_2.jpg": "new2", "IMG_3.jpg": "new3", "IMG_4.jpg": "new4", "IMG_5.jpg": "new5",
              "IMG_6.jpg": "old6", "IMG_7.jpg": "gone", "IMG_8.jpg": "new8"}
        ready, missing, already = web._match([item(n) for n in range(1, 9)], old, new, up)
        self.assertEqual([m["file"] for m in ready], ["IMG_1.jpg"])
        self.assertEqual((len(missing), already), (7, []))
        # Without upload keys, two old files can't share one new copy.
        same = [{**item(1), "mediaKey": k} for k in ("old1", "old2")]
        ready, missing, _ = web._match(same, old, {"new1": good}, {})
        self.assertEqual((len(ready), len(missing)), (1, 1))


if __name__ == "__main__":
    unittest.main()
