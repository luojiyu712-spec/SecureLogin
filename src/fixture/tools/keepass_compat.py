"""Verify the provisioning URI profile in KeePassXC with the public RFC 6238 test seed."""
import argparse
import base64
from pathlib import Path
import secrets
import subprocess
import tempfile
import time
from uuid import uuid4
from xml.etree.ElementTree import Element, ElementTree, SubElement

import pyotp


def check(cli):
    secret = base64.b32encode(b"12345678901234567890").decode()
    uri = f"otpauth://totp/SecureLogin:GatePlayer?secret={secret}&issuer=SecureLogin&algorithm=SHA1&digits=6&period=30"
    root = Element("KeePassFile")
    SubElement(root, "Meta")
    group = SubElement(SubElement(root, "Root"), "Group")
    SubElement(group, "UUID").text = base64.b64encode(uuid4().bytes).decode()
    SubElement(group, "Name").text = "Test"
    entry = SubElement(group, "Entry")
    SubElement(entry, "UUID").text = base64.b64encode(uuid4().bytes).decode()
    for key, value in (("Title", "GatePlayer"), ("otp", uri)):
        item = SubElement(entry, "String")
        SubElement(item, "Key").text = key
        SubElement(item, "Value").text = value
    with tempfile.TemporaryDirectory() as directory:
        xml = Path(directory, "public-vector.xml")
        database = Path(directory, "compatibility.kdbx")
        ElementTree(root).write(xml, encoding="utf-8", xml_declaration=True)
        password = secrets.token_urlsafe(24).encode() + b"\n"
        subprocess.run([cli, "import", "-q", "-p", "-t", "100", xml, database], input=password*2, capture_output=True, check=True)
        start = int(time.time())
        output = subprocess.run([cli, "show", "-q", "-t", database, "GatePlayer"], input=password, capture_output=True, check=True)
        auth = pyotp.parse_uri(uri)
        if not any(auth.at(t).encode() == output.stdout.strip() for t in range(start, int(time.time())+1)):
            raise RuntimeError("Authenticator code mismatch")
    print("KeePassXC imported the provisioning profile and produced the expected six-digit code.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("cli", type=Path)
    check(parser.parse_args().cli.resolve())
