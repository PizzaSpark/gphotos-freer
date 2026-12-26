import contextlib
import io
import json
import os
import tempfile
import unittest
from unittest import mock

from gphotos_freer import pipeline, web

HEIC = b"\x00\x00\x00\x18ftypheic" + b"\0" * 5000
JPEG = b"\xff\xd8\xff\xe1" + b"\1" * 5000 + b"\xff\xd9"
VIDEO = b"\x00\x00\x00\x18ftypmp42" + b"\2" * 3000


class FakeExif:
    def close(self):
        pass


class MotionTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.work = tmp.name

    def file(self, body):
        path = os.path.join(self.work, "x")
        with open(path, "wb") as f:
            f.write(body)
        return path

    def test_tells_motion_photos_from_live_photos(self):
        for body, want in ((HEIC, 0), (JPEG, 0), (b"", 0), (b"short", 0), (JPEG + VIDEO, len(VIDEO)),
                           (HEIC + b"\0\0\0\x20mpvd" + VIDEO, len(VIDEO))):
            self.assertEqual(want, web._video_inside(self.file(body)))

    def download(self, files, mark=lambda et, path, taken: None, **kw):
        """files: {name: (bytes, live)}. Returns the names that were copied, and what was asked for."""
        found = [{"mediaKey": n, "dedupKey": n, "name": n, "size": len(b) + (n == "live.heic"), "live": live} for n, (b, live) in files.items()]
        with open(os.path.join(self.work, "space-scan.json"), "w") as f:
            json.dump({"found": found}, f)
        asked = []

        async def fetch(work, todo, workers, on_file, index=0):
            for x in todo:
                asked.append(x["name"])
                on_file(x, files[x["name"]][0], None)

        @contextlib.contextmanager
        def session(work):
            yield None, mock.Mock(url="https://photos.google.com/u/0/")

        with mock.patch.multiple(web, _download_async=fetch, session=session, _mark=mark, ExifTool=FakeExif), \
                contextlib.redirect_stdout(io.StringIO()):
            web.download(self.work, "b", **kw)
        return [m["name"] for m in web._load_manifest(self.work, "b")], asked

    def test_copies_motion_photos_and_remembers_live_photos(self):
        files = {"motion.jpg": (JPEG + VIDEO, True), "live.heic": (HEIC, True), "plain.heic": (HEIC, False)}
        self.assertEqual((["motion.jpg", "plain.heic"], list(files)), self.download(files))
        self.assertEqual({"live.heic"}, web.live_photos(self.work))
        self.assertEqual([], self.download(files)[1])  # not downloaded again

    def test_leaves_it_when_marking_harms_the_video(self):
        def harm(et, path, taken):
            with open(path, "r+b") as f:
                f.truncate(os.path.getsize(path) - 10)
        self.assertEqual([], self.download({"motion.jpg": (JPEG + VIDEO, True)}, harm)[0])
        self.assertEqual(set(), web.live_photos(self.work))

    def test_a_round_of_only_live_photos_does_not_stop_the_rest(self):
        items = [{"mediaKey": k, "name": k + ".heic", "size": 10, "live": k != "c"} for k in "abc"]
        rounds = []

        def download(work, batch, which, max_bytes=None):
            left = [x["mediaKey"] for x in items if x["mediaKey"] not in web.live_photos(work)]
            rounds.append(left[0])
            os.makedirs(os.path.join(work, "staged", batch), exist_ok=True)
            with open(os.path.join(work, "staged", batch, "manifest.json"), "w") as f:
                json.dump([{"mediaKey": "c"}] if left[0] == "c" else [], f)
            if left[0] != "c":
                known = web.live_photos(work)
                with open(os.path.join(work, "live-photos.json"), "w") as f:
                    json.dump(sorted(known | {left[0]}), f)

        def trash(*_, **__):
            items.pop()
            return 0
        with mock.patch.multiple(web, scan=lambda w: list(items), download=download, trash=trash), \
                mock.patch.object(pipeline, "_cleanup"), mock.patch("gphotos_freer.check.check", return_value=0), \
                mock.patch("gphotos_freer.uploader.upload_folder", return_value=True), contextlib.redirect_stdout(io.StringIO()) as out:
            self.assertEqual(0, pipeline.run(self.work, max_rounds=5))
        self.assertEqual(["a", "b", "c"], rounds)
        self.assertIn("Only 2 Live Photos", out.getvalue())


if __name__ == "__main__":
    unittest.main()
