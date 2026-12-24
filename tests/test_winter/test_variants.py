"""The two APKs must coexist without conflicting content providers."""
import sys
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "tools"))
import build_apk as build


class Variants(unittest.TestCase):
    def test_identities(self):
        android = "{http://schemas.android.com/apk/res/android}"
        resources = ET.parse(build.RES_DIR / "values" / "winter.xml")
        for variant, package, label, filename in (
            (build.STANDARD, "com.winter.tld", "Winter", "Winter.apk"),
            (build.EXPERIMENTAL, "com.winter.tld.experimental", "Winter Experimental", "Winter-Experimental.apk"),
        ):
            with self.subTest(package=package):
                self.assertEqual(variant.package, package)
                self.assertEqual(variant.apk.name, filename)
                self.assertEqual(variant.label, label)
                manifest = ET.fromstring(build.manifest_for(variant))
                self.assertEqual(manifest.get("package"), "com.K1rAQu.Machlator")
                app = manifest.find("application")
                key = app.attrib[android + "label"].removeprefix("@string/")
                self.assertEqual(resources.findtext(f"string[@name='{key}']"), label)
                self.assertCountEqual(
                    [p.attrib[android + "authorities"] for p in app.findall("provider")],
                    [package + ".logs", package + ".saves"],
                )


if __name__ == "__main__":
    unittest.main()
