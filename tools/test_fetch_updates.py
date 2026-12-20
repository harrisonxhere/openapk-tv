"""更新索引回归测试：`python -m unittest discover -s tools -p "test_*.py" -v`

覆盖两类踩过的坑：
1. 多 ABI 变体被同包去重/截断误删 → 电视端显示「不支持」（SmartTube 2026-12-16）
2. 版本 tag 从纯修订号换成「版本号 + 修订号」→ 被误判为更旧（MyBV）
"""

import json
import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import fetch_updates as fu  # noqa: E402


def _asset(name, size=1000):
    return {"name": name, "size": size, "downloadUrl": "https://example.com/" + name}


class PickApksTest(unittest.TestCase):
    def setUp(self):
        self._meta = dict(fu.META)

    def tearDown(self):
        fu.META.clear()
        fu.META.update(self._meta)

    def _prime(self, apks, pkg, ver="", code=1, sdk=21):
        for a in apks:
            fu.META["%s@%s" % (a["name"], a["size"])] = {
                "pkg": pkg, "ver": ver, "code": code, "sdk": sdk
            }

    def test_multi_abi_same_pkg_all_kept(self):
        """SmartTube 同包 4 档 ABI 必须全留，否则部分设备被判不支持。"""
        assets = [
            _asset("SmartTube_stable_32.97_arm64-v8a.apk", 26894064),
            _asset("SmartTube_stable_32.97_armeabi-v7a.apk", 25680390),
            _asset("SmartTube_stable_32.97_x86.apk", 28558781),
            _asset("SmartTube_stable_32.97_universal.apk", 29999999),
        ]
        # 避免测试联网：预先塞进元信息缓存
        for a in assets:
            fu.META["%s@%s" % (a["name"], a["size"])] = {
                "pkg": "org.smarttube.stable", "ver": "32.97", "code": 2487, "sdk": 17
            }
        kept = fu.pick_apks(assets, "32.97s")
        self.assertEqual(len(kept), 4)
        self.assertEqual(
            [a["abi"] for a in kept], ["arm64-v8a", "armeabi-v7a", "x86", "any"]
        )
        self.assertTrue(all(a.get("pkg") == "org.smarttube.stable" for a in kept))

    def test_tv_filter_runs_before_abi_and_dedupe(self):
        """手机包 + 电视包混发：先筛电视包，不能因为手机包 arm64 排在前面就选它。"""
        assets = [
            _asset("MyApp-1.2-arm64-v8a.apk", 1001),
            _asset("MyApp-1.2-android-tv-arm64-v8a.apk", 1002),
        ]
        fu.META["MyApp-1.2-arm64-v8a.apk@1001"] = {
            "pkg": "com.example.phone", "ver": "1.2", "code": 12, "sdk": 21
        }
        fu.META["MyApp-1.2-android-tv-arm64-v8a.apk@1002"] = {
            "pkg": "com.example.tv", "ver": "1.2", "code": 12, "sdk": 21
        }
        kept = fu.pick_apks(assets, "v1.2")
        self.assertEqual([a["name"] for a in kept], ["MyApp-1.2-android-tv-arm64-v8a.apk"])

    def test_same_pkg_same_abi_guard_dropped_in_favor_of_standard(self):
        """同包同 ABI 的 standard / guard 变体只留 standard。"""
        assets = [
            _asset("Aerial-TV-v2.24-standard.apk", 2001),
            _asset("Aerial-TV-v2.24-guard.apk", 2002),
        ]
        for a in assets:
            fu.META["%s@%s" % (a["name"], a["size"])] = {
                "pkg": "app.orchard.tv", "ver": "2.24", "code": 180, "sdk": 21
            }
        kept = fu.pick_apks(assets, "v2.24")
        self.assertEqual([a["name"] for a in kept], ["Aerial-TV-v2.24-standard.apk"])

    def test_herald_remote_keys_dropped_and_standard_kept(self):
        """Herald：herald-x.apk 主包优先于 remote-shortcut；remote-keys 是独立包名附加件，不进更新索引。"""
        assets = [
            _asset("herald-0.9.3-remote-keys.apk", 45844),
            _asset("herald-0.9.3-remote-shortcut.apk", 4103933),
            _asset("herald-0.9.3.apk", 4103933),
        ]
        fu.META["herald-0.9.3-remote-keys.apk@45844"] = {
            "pkg": "co.tbrkr.herald.remote", "ver": "0.9.3", "code": 33, "sdk": 26
        }
        for name in ("herald-0.9.3-remote-shortcut.apk", "herald-0.9.3.apk"):
            fu.META["%s@4103933" % name] = {
                "pkg": "co.tbrkr.herald", "ver": "0.9.3", "code": 33, "sdk": 26
            }
        kept = fu.pick_apks(assets, "v0.9.3")
        names = [a["name"] for a in kept]
        self.assertIn("herald-0.9.3.apk", names)
        self.assertNotIn("herald-0.9.3-remote-shortcut.apk", names)
        kept = fu.drop_subpackage_apks(kept, "co.tbrkr.herald")
        self.assertEqual([a["name"] for a in kept], ["herald-0.9.3.apk"])

    def test_dedupe_cap_is_after_dedupe_not_before(self):
        """截断必须在去重之后：超过上限也不能把 universal 兜底包挤掉。"""
        names = [
            "App_1.0_arm64-v8a.apk",
            "App_1.0_armeabi-v7a.apk",
            "App_1.0_x86.apk",
            "App_1.0_universal.apk",
        ]
        assets = [_asset(n, 3000 + i) for i, n in enumerate(names)]
        for a in assets:
            fu.META["%s@%s" % (a["name"], a["size"])] = {
                "pkg": "com.example.app", "ver": "1.0", "code": 1, "sdk": 21
            }
        kept = fu.pick_apks(assets, "v1.0")
        self.assertEqual({a["name"] for a in kept}, set(names))

    def test_apkmeta_key_includes_digest_when_size_unchanged(self):
        """同名同大小的连续两版（看电视 v6.7.8 → v6.8.0）不能命中上一版的元信息缓存。

        两版 leanback-arm64_v8a.apk 都是 94196524 字节：旧缓存按 name@size 存了
        v6.7.8/678，v6.8.0 的索引就会写出 tag=v6.8.0、ver=6.7.8，电视端比已装的
        6.7.8 永远判「已是最新」。摘要变了必须各用各的缓存。
        """
        old = [
            {"name": "leanback-arm64_v8a.apk", "abi": "arm64-v8a", "url": "u1", "size": 94196524,
             "digest": "sha256:" + "a" * 64},
            {"name": "leanback-armeabi_v7a.apk", "abi": "armeabi-v7a", "url": "u2", "size": 81138784,
             "digest": "sha256:" + "b" * 64},
        ]
        new = [
            {"name": "leanback-arm64_v8a.apk", "abi": "arm64-v8a", "url": "u3", "size": 94196524,
             "digest": "sha256:" + "c" * 64},
            {"name": "leanback-armeabi_v7a.apk", "abi": "armeabi-v7a", "url": "u4", "size": 81138784,
             "digest": "sha256:" + "d" * 64},
        ]
        # 旧缓存按 name@size 存了 v6.7.8（历史遗留键）；新包按 digest 查不到，不能用它
        for a in old:
            fu.META["%s@%s" % (a["name"], a["size"])] = {
                "pkg": "com.watchtv.tv", "ver": "6.7.8", "code": 678, "sdk": 24
            }
        for a in new:
            fu.META[fu.meta_key(a)] = {
                "pkg": "com.watchtv.tv", "ver": "6.8.0", "code": 680, "sdk": 24
            }
        got = fu.annotate_apks([dict(a) for a in new])
        self.assertEqual([a["ver"] for a in got], ["6.8.0", "6.8.0"])
        self.assertEqual([a["code"] for a in got], [680, 680])
        # 没有 digest（GraphQL / apkFeed / 老调用）时仍退回 name@size
        self.assertEqual(fu.meta_key({"name": "x.apk", "size": 5}), "x.apk@5")


class CompareTest(unittest.TestCase):
    def test_revision_switch_new_tag_is_newer(self):
        """MyBV：alpha-r1125 → v1.1.0.r1241.e916647f.release 必须判为更新。"""
        new = "v1.1.0.r1241.e916647f.release"
        old = "alpha-r1125"
        self.assertEqual(fu.compare(new, old), 1)
        self.assertEqual(fu.compare(old, new), -1)
        self.assertTrue(fu.rev_only(old))

    def test_rev_of_ignores_dotted_release(self):
        """r0.6.5 是 release 0.6.5，不是修订号 0。"""
        self.assertIsNone(fu.rev_of("r0.6.5"))
        self.assertEqual(fu.compare("v0.6.5", "v0.6.4"), 1)
        self.assertFalse(fu.rev_only("v7a-stable-20260706-r5"))

    def test_plain_versions(self):
        self.assertEqual(fu.compare("v1.2.0", "v1.1.9"), 1)
        self.assertEqual(fu.compare("v1.2.0", "v1.2.0"), 0)
        self.assertIsNone(fu.compare("nightly", "v1.2.0"))


class ValidateEntriesTest(unittest.TestCase):
    def test_rejects_duplicate_pkg_abi(self):
        bad = {
            "x": {
                "apks": [
                    {"name": "a.apk", "url": "u1", "abi": "arm64-v8a", "pkg": "p"},
                    {"name": "b.apk", "url": "u2", "abi": "arm64-v8a", "pkg": "p"},
                ]
            }
        }
        with self.assertRaises(ValueError):
            fu.validate_entries(bad)

    def test_rejects_missing_apk(self):
        with self.assertRaises(ValueError):
            fu.validate_entries({"x": {"apks": []}})

    def test_committed_index_is_valid(self):
        path = os.path.join(
            os.path.dirname(os.path.abspath(__file__)), "..", "data", "updates", "updates.json"
        )
        with open(path, encoding="utf-8") as f:
            doc = json.load(f)
        fu.validate_entries(doc.get("apps") or {})
        st = (doc.get("apps") or {}).get("yuliskov-smarttube")
        if st:
            # 线上 SmartTube 必须保留 arm64-v8a；只剩 x86 会让大多数电视判不支持
            self.assertIn("arm64-v8a", {a.get("abi") for a in st.get("apks") or []})
            self.assertGreaterEqual(len(st.get("apks") or []), 2)


if __name__ == "__main__":
    unittest.main()
