import pytest
from cryptography.fernet import Fernet
from pydantic import ValidationError

from app.config import Settings
from app.security import CryptoError, SecretBox, hash_password, mask_api_key, verify_password
from tests.conftest import make_settings


def test_encrypt_decrypt_roundtrip_and_not_plaintext():
    box = SecretBox(Fernet.generate_key().decode())
    token = box.encrypt("my-secret-value")
    assert "my-secret-value" not in token
    assert box.decrypt(token) == "my-secret-value"
    assert box.encrypt("my-secret-value") != token  # random IV


def test_decrypt_with_wrong_key_fails():
    token = SecretBox(Fernet.generate_key().decode()).encrypt("x")
    with pytest.raises(CryptoError):
        SecretBox(Fernet.generate_key().decode()).decrypt(token)


def test_decrypt_garbage_fails():
    with pytest.raises(CryptoError):
        SecretBox(Fernet.generate_key().decode()).decrypt("not-a-token")


@pytest.mark.parametrize(
    "key,expected",
    [
        ("vmPUZE6mv9SD5VNHk4HlWFsOr6aKE2zvsw0MuIgwCIPy6utIco14y7Ju91duEh8A", "vmPU...Eh8A"),
        ("123456789", "1234...6789"),
        ("12345678", "********"),
        ("", ""),
    ],
)
def test_mask_api_key(key, expected):
    assert mask_api_key(key) == expected


def test_password_hashing():
    h = hash_password("p" * 200)  # longer than bcrypt's 72-byte limit
    assert h != "p" * 200
    assert verify_password("p" * 200, h)
    assert not verify_password("p" * 199, h)
    assert not verify_password("x", "not-a-hash")


def test_settings_validate_secrets(tmp_path):
    with pytest.raises(ValidationError):
        make_settings(str(tmp_path / "a.db"), encryption_master_key="not-a-fernet-key")
    with pytest.raises(ValidationError):
        make_settings(str(tmp_path / "a.db"), secret_key="short")
    with pytest.raises(ValidationError):
        make_settings(str(tmp_path / "a.db"), admin_password="short")


def test_cors_origin_list_parsing(tmp_path):
    s: Settings = make_settings(str(tmp_path / "a.db"), cors_origins="http://a.com/, http://b.com ,")
    assert s.cors_origin_list == ["http://a.com", "http://b.com"]
