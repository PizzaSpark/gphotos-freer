import contextlib
import io
import json
import os
import tempfile
import unittest
from unittest import mock

import gphotos_freer
from gphotos_freer import inbox, menu, pipeline, update, web


class FakeExif:
    def run(self, *_):
        return "2020:01:01 00:00:00"

    def close(self):
        pass


class Base(unittest.TestCase):
    def setUp(self):
        t = tempfile.TemporaryDirectory()
        self.addCleanup(t.cleanup)
        self.work, self.src = os.path.join(t.name, "work"), os.path.join(t.name, "src")
        os.makedirs(self.work)
        self.out = io.StringIO()
        out = contextlib.redirect_stdout(self.out)
        out.__enter__()
        self.addCleanup(out.__exit__, None, None, None)

    def patch(self, target, value):
        p = mock.patch(target, value)
        self.addCleanup(p.stop)
        return p.start()


class MacTest(Base):
    def make(self, *parts):
        path = os.path.join(self.src, *parts)
        os.makedirs(os.path.dirname(path), exist_ok=True)
        open(path, "w").close()
        return path

    def test_skips_mac_helper_files_and_the_photos_library(self):
        want = [self.make("a.jpg"), self.make("sub", "b.jpg")]
        self.make("._a.jpg")
        self.make("Photos Library.photoslibrary", "resources", "derivatives", "c.jpg")
        self.assertEqual(sorted(inbox.collect([self.src])), sorted(want))
        self.assertEqual(self.out.getvalue().count("Export Unmodified Originals"), 1)
        self.assertEqual(inbox.collect([os.path.join(self.src, "Photos Library.photoslibrary")]), [])

    @unittest.skipIf(os.name == "nt", "Windows drops paths in quotes instead")
    def test_folders_dragged_into_the_mac_terminal(self):
        a, b = self.make("My Photos", "it's (1).jpg"), self.make("b.jpg")
        esc = a.replace(" ", "\\ ").replace("'", "\\'").replace("(", "\\(").replace(")", "\\)")
        self.assertEqual(menu.dropped(esc), [a])
        self.assertEqual(menu.dropped(f"{esc} {b}"), [a, b])
        self.assertEqual(menu.dropped(a), [a])
        self.assertEqual(menu.dropped(f"'{b}'"), [b])
        self.assertRaises(SystemExit, menu.dropped, esc + "x")

    @unittest.skipIf(os.name != "nt", "Windows only")
    def test_paths_in_quotes_on_windows(self):
        self.assertEqual(menu.dropped('"C:\\My Photos"'), ["C:\\My Photos"])
        self.assertEqual(menu.dropped(""), [])


class UploadTest(Base):
    def setUp(self):
        super().setUp()
        self.sent, self.bad, self.most = [], set(), 0
        self.patch("gphotos_freer.inbox.ExifTool", FakeExif)
        self.patch("gphotos_freer.check.check", lambda work: 0)
        self.patch("gphotos_freer.auth.load", lambda work: "token")
        self.patch("gphotos_freer.uploader.upload_folder", self.fake_upload)
        self.patch("gphotos_freer.inbox.BATCH_FILES", 2)
        for i in range(5):
            self.put(f"{i}.jpg")

    def put(self, name, text="x"):
        path = os.path.join(self.src, name)
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "w") as f:
            f.write(text)

    def fake_upload(self, folder, work, serial=None):
        files = os.listdir(folder)
        self.most = max(self.most, len(files))
        good = [f for f in files if f not in self.bad]
        self.sent += good
        with open(folder + "-upload.json", "w") as f:
            json.dump({folder + "/" + n: "key" + n for n in good}, f)
        return len(good) == len(files)

    def staged(self):
        return os.listdir(os.path.join(self.work, "staged"))

    def progress(self):
        return os.path.exists(os.path.join(self.work, inbox.PROGRESS))

    def test_small_parts_then_cleans_up(self):
        self.put("sub/1.jpg")  # same name in another folder
        self.assertEqual(inbox.upload([self.src], self.work), 0)
        self.assertEqual(len(set(self.sent)), 6)
        self.assertEqual(self.most, 2)
        self.assertEqual(self.staged(), [])
        self.assertFalse(self.progress())
        self.assertEqual(len(os.listdir(self.src)), 6)

    def test_retries_only_what_failed(self):
        self.bad = {"1.jpg"}
        self.assertEqual(inbox.upload([self.src], self.work), 2)
        self.assertEqual(self.staged(), [])
        self.bad, self.sent = set(), []
        self.assertEqual(inbox.upload([self.src], self.work), 0)
        self.assertEqual(self.sent, ["1.jpg"])
        self.assertFalse(self.progress())

    def test_carries_on_after_being_stopped(self):
        real, calls = self.fake_upload, []

        def cut_off(*a):
            calls.append(1)
            if len(calls) == 2:
                raise KeyboardInterrupt
            return real(*a)
        with mock.patch("gphotos_freer.uploader.upload_folder", cut_off), self.assertRaises(KeyboardInterrupt):
            inbox.upload([self.src], self.work)
        self.assertEqual(self.staged(), [])
        self.sent = []
        self.put("4.jpg", "edited since")
        self.assertEqual(inbox.upload([self.src], self.work), 0)
        self.assertEqual(sorted(self.sent), ["2.jpg", "3.jpg", "4.jpg"])

    def test_stops_when_everything_fails(self):
        self.bad = {f"{i}.jpg" for i in range(5)}
        self.assertEqual(inbox.upload([self.src], self.work), 2)
        self.assertIn("Two parts in a row", self.out.getvalue())

    def test_full_disk_stops_before_copying(self):
        with mock.patch("shutil.disk_usage", lambda p: mock.Mock(free=10)):
            self.assertEqual(inbox.upload([self.src], self.work), 3)
        self.assertEqual(self.sent, [])

    def test_stops_if_the_trick_closes_midway(self):
        answers = iter([0, 1])
        with mock.patch("gphotos_freer.check.check", lambda w: next(answers)), \
                mock.patch("gphotos_freer.inbox.RECHECK_SECONDS", -1):
            self.assertEqual(inbox.upload([self.src], self.work), 1)
        self.assertEqual(self.sent, [])


class RunTest(Base):
    def run_with(self, found):
        with mock.patch("gphotos_freer.check.check", lambda w: 0), \
                mock.patch("gphotos_freer.web.scan", lambda w: found), \
                mock.patch("gphotos_freer.web.download", side_effect=AssertionError("nothing to download")):
            return pipeline.run(self.work)

    def test_only_live_photos_left_is_done(self):
        with open(os.path.join(self.work, "live-photos.json"), "w") as f:
            f.write('["a"]')
        self.assertEqual(self.run_with([{"mediaKey": "a", "name": "a.heic", "live": True, "spaceTaken": 5_000_000}]), 0)
        self.assertIn("All done! Only 1 Live Photos", self.out.getvalue())

    def test_nothing_left(self):
        self.assertEqual(self.run_with([]), 0)


class MenuTest(Base):
    def menu(self, *answers, version=None, how="key", **patches):
        self.patch("gphotos_freer.update.Checker", lambda: mock.Mock(result=lambda: version))
        self.patch("gphotos_freer.update.how", lambda: how)
        self.patch("gphotos_freer.accounts.known", lambda b: ["me@gmail.com"])
        self.patch("gphotos_freer.auth.load", lambda w: "token")
        with mock.patch("builtins.input", side_effect=list(answers)):
            return menu.main_menu(self.work)

    def test_problems_go_back_to_the_menu(self):
        errors = [RuntimeError("Page.goto: net::ERR_INTERNET_DISCONNECTED"), SystemExit("Chrome or Edge not found."),
                  RuntimeError("odd\nstack")]
        self.patch("gphotos_freer.check.check", mock.Mock(side_effect=errors))
        self.assertEqual(self.menu("5", "", "5", "", "5", "", "7"), 0)
        for text in ("Check your internet", "Chrome or Edge not found.", "a problem: odd\n"):
            self.assertIn(text, self.out.getvalue())
        with open(os.path.join(self.work, "error-log.txt")) as f:
            self.assertIn("Traceback", f.read())

    def test_round_size(self):
        with mock.patch("builtins.input", side_effect=["five", "-1", "nan", "2,5"]):
            self.assertEqual(menu.ask_number("GB", 5), 2.5)

    def test_update(self):
        self.assertEqual(self.menu("8", version="9.0"), update.EXIT_CODE)

    def test_update_in_a_clone(self):
        self.assertEqual(self.menu("8", "7", version="9.0", how="git"), 0)
        self.assertIn("git pull", self.out.getvalue())


class AlbumTest(Base):
    """web.trash() against a pretend Google: old copies go only once the new ones have their albums."""
    def setUp(self):
        super().setUp()
        self.patch("time.sleep", lambda s: None)
        self.lib = {}
        for i in "abcd":
            self.lib["old" + i] = {"albums": [], "favorite": False, "dedupKey": "d-old" + i}
            self.lib["new" + i] = {"albums": [], "favorite": False, "dedupKey": "d-new" + i}
        self.lib["olda"]["albums"] = [self.album("trip"), self.album("family", shared=True)]
        self.lib["olda"]["favorite"] = True
        self.lib["oldb"]["albums"] = [self.album("trip"), self.album("best")]
        self.trashed, self.broken = [], set()
        folder = os.path.join(self.work, "staged", "b")
        os.makedirs(folder)
        man = [{"file": i + ".jpg", "name": i + ".jpg", "mediaKey": "old" + i, "dedupKey": "d-old" + i, "size": 5,
                "url": "https://photos.google.com/photo/x"} for i in "abcd"]
        with open(os.path.join(folder, "manifest.json"), "w") as f:
            json.dump(man, f)
        with open(folder + "-upload.json", "w") as f:
            json.dump({f"{folder}/{i}.jpg": "new" + i for i in "abcd"}, f)
        page = mock.Mock(url="https://photos.google.com/u/0/")
        self.patch("gphotos_freer.web.session", lambda w: contextlib.nullcontext((None, page)))
        self.patch("gphotos_freer.web.call", self.google)

    @staticmethod
    def album(name, shared=False):
        return {"key": name, "title": name, "shared": shared}

    def google(self, page, work, js, arg=None):
        if "recentUploads" in js:
            return []
        if "spaceInfo" in js:
            return {k: {"takesUpSpace": k.startswith("old") and "d-" + k not in self.trashed, "original": True,
                        "size": 5, "taken": 1} for k in arg}
        if "belongings" in js:
            return {k: json.loads(json.dumps(self.lib[k])) for k in arg if k in self.lib}
        if "addToAlbum" in js:
            if arg[0] not in self.broken:
                for k in arg[1]:
                    self.lib[k]["albums"].append(self.album(arg[0]))
            return None
        if "favorite" in js:
            for v in self.lib.values():
                v["favorite"] |= v["dedupKey"] in arg
            return None
        self.trashed += arg
        return len(arg)

    def albums(self, key):
        return [a["key"] for a in self.lib[key]["albums"]]

    def test_carries_over_own_albums_and_favourites(self):
        self.assertEqual(web.trash(self.work, "b", yes=True), 0)
        self.assertEqual((self.albums("newa"), self.albums("newb"), self.albums("newc")), (["trip"], ["trip", "best"], []))
        self.assertEqual([k for k in self.lib if k.startswith("new") and self.lib[k]["favorite"]], ["newa"])
        self.assertEqual(len(self.trashed), 4)

    def test_keeps_old_copies_when_it_does_not_work(self):
        self.broken = {"best"}
        del self.lib["oldd"]  # can't be read
        self.assertEqual(web.trash(self.work, "b", yes=True), 2)
        self.assertEqual(self.trashed, ["d-olda", "d-oldc"])
        self.assertEqual(web.trash.last["missing"], 2)

    def test_cancelling_changes_nothing(self):
        with mock.patch("builtins.input", return_value="no"):
            self.assertEqual(web.trash(self.work, "b"), 1)
        self.assertEqual((self.trashed, self.albums("newa")), ([], []))
        with open(os.path.join(self.work, "review-b.html"), encoding="utf-8") as f:
            self.assertIn("Favourite, trip, family (shared, not kept)", f.read())


class VersionTest(unittest.TestCase):
    def test_newer(self):
        self.assertEqual(update.newer('x\n__version__ = "1.10.0"\n', "1.9.0"), "1.10.0")
        for text in ('__version__ = "1.9.0"', '__version__ = "1.8"', "<html>", '__version__ = "evil"'):
            self.assertIsNone(update.newer(text, "1.9.0"))

    def test_versions_match(self):
        with open(os.path.join(os.path.dirname(__file__), "..", "pyproject.toml"), encoding="utf-8") as f:
            self.assertIn(f'version = "{gphotos_freer.__version__}"', f.read())


if __name__ == "__main__":
    unittest.main()
