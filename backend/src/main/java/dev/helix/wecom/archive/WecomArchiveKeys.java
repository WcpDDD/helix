package dev.helix.wecom.archive;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;

final class WecomArchiveKeys {

	private WecomArchiveKeys() {
	}

	static PrivateKey read(Path path) throws Exception {
		String pem = Files.readString(path);
		boolean pkcs1 = pem.contains("BEGIN RSA PRIVATE KEY");
		String body = pem.replace("-----BEGIN RSA PRIVATE KEY-----", "")
				.replace("-----END RSA PRIVATE KEY-----", "")
				.replace("-----BEGIN PRIVATE KEY-----", "")
				.replace("-----END PRIVATE KEY-----", "")
				.replaceAll("\\s", "");
		byte[] der = Base64.getDecoder().decode(body);
		if (pkcs1) {
			der = pkcs8(der);
		}
		return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
	}

	private static byte[] pkcs8(byte[] pkcs1) {
		byte[] version = { 0x02, 0x01, 0x00 };
		byte[] algorithm = { 0x30, 0x0d, 0x06, 0x09, 0x2a, (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xf7, 0x0d, 0x01,
				0x01, 0x01, 0x05, 0x00 };
		byte[] octet = der(0x04, pkcs1);
		return der(0x30, concat(version, algorithm, octet));
	}

	private static byte[] der(int tag, byte[] content) {
		byte[] length = length(content.length);
		byte[] out = new byte[1 + length.length + content.length];
		out[0] = (byte) tag;
		System.arraycopy(length, 0, out, 1, length.length);
		System.arraycopy(content, 0, out, 1 + length.length, content.length);
		return out;
	}

	private static byte[] length(int value) {
		if (value < 128) {
			return new byte[] { (byte) value };
		}
		int size = value < 256 ? 1 : value < 65536 ? 2 : 3;
		byte[] out = new byte[1 + size];
		out[0] = (byte) (0x80 | size);
		for (int i = size; i > 0; i--) {
			out[i] = (byte) (value & 0xff);
			value >>= 8;
		}
		return out;
	}

	private static byte[] concat(byte[]... parts) {
		int size = 0;
		for (byte[] part : parts) {
			size += part.length;
		}
		byte[] out = new byte[size];
		int offset = 0;
		for (byte[] part : parts) {
			System.arraycopy(part, 0, out, offset, part.length);
			offset += part.length;
		}
		return out;
	}

}
