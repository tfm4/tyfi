import io
import os
import unittest
from unittest.mock import patch
from cryptography.exceptions import InvalidTag
import backup


class BackupTest(unittest.TestCase):
    secret = bytes(range(32))
    payload = b'PGDMP' + b'test-only-financial-record' * 100000

    def encrypted(self):
        result = io.BytesIO()
        backup.encrypt(io.BytesIO(self.payload), result, self.secret)
        return result.getvalue()

    def test_roundtrip_randomized_and_no_plaintext(self):
        first, second = self.encrypted(), self.encrypted()
        self.assertNotEqual(first, second)
        self.assertNotIn(b'test-only-financial-record', first)
        output = io.BytesIO()
        backup.decrypt(io.BytesIO(first), output, self.secret)
        self.assertEqual(self.payload, output.getvalue())

    def test_reads_authenticated_legacy_backup(self):
        with patch.object(backup, 'MAGIC', backup.LEGACY_MAGIC):
            encrypted = self.encrypted()
        output = io.BytesIO()
        backup.decrypt(io.BytesIO(encrypted), output, self.secret)
        self.assertEqual(self.payload, output.getvalue())
        with self.assertRaises(InvalidTag):
            backup.decrypt(io.BytesIO(encrypted[:-1] + bytes([encrypted[-1] ^ 1])),
                           io.BytesIO(), self.secret)

    def test_tampering_truncation_and_wrong_key(self):
        encrypted = self.encrypted()
        variants = [encrypted[:-1], encrypted[:-16], encrypted + b'x']
        for index in (len(backup.MAGIC), len(backup.MAGIC) + 12, len(encrypted) - 1):
            changed = bytearray(encrypted)
            changed[index] ^= 1
            variants.append(bytes(changed))
        for value in variants:
            with self.subTest(length=len(value)):
                with self.assertRaises((InvalidTag, ValueError)):
                    backup.decrypt(io.BytesIO(value), io.BytesIO(), self.secret)
        with self.assertRaises(InvalidTag):
            backup.decrypt(io.BytesIO(encrypted), io.BytesIO(), bytes(32))

    @patch('backup.subprocess.run')
    @patch('backup.pg_environment', return_value={})
    def test_restore_starts_only_after_authentication(self, environment, run):
        encrypted = self.encrypted()
        with patch('backup.key', return_value=self.secret):
            with self.assertRaises(InvalidTag):
                backup.restore(io.BytesIO(encrypted[:-1]), 'finance_restore_check')
            run.assert_not_called()
            def check_verified(*args, **kwargs):
                # Read the actual descriptor as pg_restore does, bypassing Python buffering.
                chunks = []
                while chunk := os.read(kwargs['stdin'].fileno(), backup.CHUNK):
                    chunks.append(chunk)
                self.assertEqual(self.payload, b''.join(chunks))
                self.assertIn('finance_restore_check', args[0])
                self.assertIn('--single-transaction', args[0])
            run.side_effect = check_verified
            backup.restore(io.BytesIO(encrypted), 'finance_restore_check')
            run.assert_called_once()

    @patch('backup.subprocess.run')
    @patch('backup.pg_environment', return_value={})
    def test_legacy_requires_explicit_flag_and_target_is_restricted(self, environment, run):
        with patch('backup.key', return_value=self.secret):
            with self.assertRaises(ValueError):
                backup.restore(io.BytesIO(self.payload), 'finance_restore_check')
        run.assert_not_called()
        with self.assertRaises(ValueError):
            backup.restore(io.BytesIO(self.payload), '/tmp/arbitrary', True)
        backup.restore(io.BytesIO(self.payload), 'finance_restore_check', True)
        run.assert_called_once()


if __name__ == '__main__':
    unittest.main()
