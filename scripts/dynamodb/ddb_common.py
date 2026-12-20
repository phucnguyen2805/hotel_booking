"""Tiện ích dùng chung cho các script DynamoDB của Hotel Booking.

Chỉ chạy trên DynamoDB Local: endpoint phải là localhost/127.0.0.1/host.docker.internal.
Endpoint lấy từ biến môi trường DDB_ENDPOINT (mặc định http://localhost:8000) hoặc tham số --endpoint.
"""
import argparse
import json
import sys
from urllib.parse import urlparse

import boto3

TABLE = "HotelBooking"
LOCAL_HOSTS = {"localhost", "127.0.0.1", "host.docker.internal"}


def client_from_args(description):
    p = argparse.ArgumentParser(description=description)
    p.add_argument("--endpoint", default=None, help="mặc định lấy DDB_ENDPOINT hoặc http://localhost:8000")
    args = p.parse_args()
    import os
    endpoint = args.endpoint or os.environ.get("DDB_ENDPOINT", "http://localhost:8000")
    host = urlparse(endpoint).hostname
    if host not in LOCAL_HOSTS:
        print(f"TỪ CHỐI: endpoint {endpoint} không phải DynamoDB Local", file=sys.stderr)
        sys.exit(2)
    print(f"Endpoint: {endpoint}  Bảng: {TABLE}")
    return boto3.client("dynamodb", endpoint_url=endpoint, region_name="us-east-1",
                        aws_access_key_id="local", aws_secret_access_key="local")


def S(v):
    return {"S": str(v)}


def N(v):
    return {"N": str(v)}


class Checker:
    """In từng bước và ghi PASS/FAIL; thoát mã 1 nếu có bước FAIL."""

    def __init__(self):
        self.results = []

    def step(self, code, title, expected, actual, ok):
        status = "PASS" if ok else "FAIL"
        self.results.append({"step": code, "title": title, "expected": expected, "actual": actual, "status": status})
        print(f"\n[{code}] {title}\n  Kỳ vọng : {expected}\n  Thực tế : {actual}\n  Kết quả : {status}")

    def finish(self, out_json=None):
        passed = sum(r["status"] == "PASS" for r in self.results)
        print(f"\nTỔNG: {passed}/{len(self.results)} PASS")
        if out_json:
            with open(out_json, "w", encoding="utf-8") as f:
                json.dump(self.results, f, ensure_ascii=False, indent=1)
        sys.exit(0 if passed == len(self.results) else 1)
