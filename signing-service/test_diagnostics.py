import os
import tempfile
import unittest
from pathlib import Path

from fastapi import FastAPI
from fastapi.testclient import TestClient

import diagnostics


class DiagnosticsApiTests(unittest.TestCase):
    def setUp(self):
        self.temp_dir = tempfile.TemporaryDirectory()
        diagnostics.DB_PATH = Path(self.temp_dir.name) / "diagnostics.sqlite3"
        os.environ["SIGNING_ADMIN_TOKEN"] = "test-admin-token"
        app = FastAPI()
        app.include_router(diagnostics.router)
        self.client = TestClient(app)

    def tearDown(self):
        self.client.close()
        self.temp_dir.cleanup()
        os.environ.pop("SIGNING_ADMIN_TOKEN", None)

    def payload(self, **overrides):
        data = {
            "app_id": "tv-apk",
            "package_name": "com.dincer552.tvremote",
            "version_name": "1.2.3",
            "version_code": 123,
            "android_version": "14",
            "device": {"manufacturer": "Xiaomi", "model": "Redmi"},
            "events": [{"event": "wifi_connected", "level": "INFO", "message": "TV link ready"}],
        }
        data.update(overrides)
        return data

    def test_ingest_and_admin_read(self):
        response = self.client.post(
            "/v1/diagnostics/logs",
            headers={"X-Diagnostics-App": "tv-apk"},
            json=self.payload(),
        )
        self.assertEqual(response.status_code, 200, response.text)
        self.assertEqual(response.json()["accepted_events"], 1)

        query = self.client.get(
            "/v1/diagnostics/recent",
            headers={"Authorization": "Bearer test-admin-token"},
        )
        self.assertEqual(query.status_code, 200, query.text)
        self.assertEqual(query.json()["events"][0]["app_id"], "tv-apk")
        self.assertEqual(query.json()["counts"][0]["total"], 1)

    def test_reject_unknown_app(self):
        response = self.client.post(
            "/v1/diagnostics/logs",
            json=self.payload(app_id="unknown"),
        )
        self.assertEqual(response.status_code, 400)

    def test_reject_package_mismatch(self):
        response = self.client.post(
            "/v1/diagnostics/logs",
            json=self.payload(package_name="com.other.app"),
        )
        self.assertEqual(response.status_code, 403)

    def test_redacts_access_tokens(self):
        response = self.client.post(
            "/v1/diagnostics/logs",
            json=self.payload(events=[{"event": "auth", "message": "token=do-not-store"}]),
        )
        self.assertEqual(response.status_code, 200)
        query = self.client.get(
            "/v1/diagnostics/recent",
            headers={"Authorization": "Bearer test-admin-token"},
        )
        self.assertNotIn("do-not-store", query.text)
        self.assertIn("<redacted>", query.text)

    def test_admin_query_requires_token(self):
        response = self.client.get("/v1/diagnostics/recent")
        self.assertEqual(response.status_code, 401)

    def test_health(self):
        response = self.client.get("/v1/diagnostics/health")
        self.assertEqual(response.status_code, 200)
        self.assertTrue(response.json()["ok"])


if __name__ == "__main__":
    unittest.main()
