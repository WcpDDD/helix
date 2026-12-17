package dev.helix.wecom.archive;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.Pointer;

/** 企业微信会话存档 Finance SDK。只在有对应平台动态库的机器上加载。 */
final class WecomFinanceSdk implements AutoCloseable {

	private final Finance finance;

	private final Pointer sdk;

	private WecomFinanceSdk(Finance finance, Pointer sdk) {
		this.finance = finance;
		this.sdk = sdk;
	}

	static WecomFinanceSdk open(String library, String corpId, String secret, String cert) {
		Finance finance = Native.load(library, Finance.class);
		Pointer sdk = finance.NewSdk();
		int code = finance.Init(sdk, corpId, secret, cert == null ? "" : cert);
		if (code != 0) {
			finance.DestroySdk(sdk);
			throw new IllegalStateException("会话存档 SDK 初始化失败 " + code);
		}
		return new WecomFinanceSdk(finance, sdk);
	}

	String chatData(long seq, int limit) {
		Pointer slice = finance.NewSlice();
		try {
			int code = finance.GetChatData(sdk, seq, limit, "", "", 20, slice);
			if (code != 0) {
				throw new IllegalStateException("拉取会话失败 " + code);
			}
			return text(slice);
		}
		finally {
			finance.FreeSlice(slice);
		}
	}

	String decrypt(String key, String cipher) {
		Pointer slice = finance.NewSlice();
		try {
			int code = finance.DecryptData(key, cipher, slice);
			if (code != 0) {
				throw new IllegalStateException("解密失败 " + code);
			}
			return text(slice);
		}
		finally {
			finance.FreeSlice(slice);
		}
	}

	/** 按 512KB 分片把一个附件写到目标文件。写完才换成正式文件名。 */
	void download(String sdkfileid, Path path) throws IOException {
		Path directory = path.getParent();
		if (directory != null) {
			Files.createDirectories(directory);
		}
		Path partial = path.resolveSibling(path.getFileName() + ".part");
		String index = "";
		try (OutputStream out = Files.newOutputStream(partial)) {
			while (true) {
				Pointer media = finance.NewMediaData();
				try {
					int code = finance.GetMediaData(sdk, index, sdkfileid, "", "", 15, media);
					if (code != 0) {
						throw new IOException("附件拉取失败 " + code);
					}
					long length = finance.GetDataLen(media);
					if (length > 0) {
						if (length > Integer.MAX_VALUE) {
							throw new IOException("附件分片过大");
						}
						Pointer data = finance.GetData(media);
						out.write(data.getByteArray(0, (int) length));
					}
					if (finance.IsMediaDataFinish(media) == 1) {
						break;
					}
					Pointer next = finance.GetOutIndexBuf(media);
					index = next == null ? "" : next.getString(0);
					if (index == null || index.isEmpty()) {
						throw new IOException("附件分片没有下一页");
					}
				}
				finally {
					finance.FreeMediaData(media);
				}
			}
		}
		catch (IOException | RuntimeException exception) {
			Files.deleteIfExists(partial);
			throw exception;
		}
		Files.move(partial, path, StandardCopyOption.REPLACE_EXISTING);
	}

	private String text(Pointer slice) {
		int length = finance.GetSliceLen(slice);
		if (length <= 0) {
			return "";
		}
		Pointer content = finance.GetContentFromSlice(slice);
		return new String(content.getByteArray(0, length), StandardCharsets.UTF_8);
	}

	@Override
	public void close() {
		finance.DestroySdk(sdk);
	}

	interface Finance extends Library {

		Pointer NewSdk();

		int Init(Pointer sdk, String corpId, String secret, String certPath);

		Pointer NewSlice();

		void FreeSlice(Pointer slice);

		Pointer GetContentFromSlice(Pointer slice);

		int GetSliceLen(Pointer slice);

		int GetChatData(Pointer sdk, long seq, int limit, String proxy, String passwd, int timeout, Pointer chatData);

		int DecryptData(String encryptKey, String encryptMsg, Pointer msg);

		Pointer NewMediaData();

		void FreeMediaData(Pointer media);

		int GetMediaData(Pointer sdk, String index, String sdkfileid, String proxy, String passwd, int timeout,
				Pointer media);

		Pointer GetOutIndexBuf(Pointer media);

		Pointer GetData(Pointer media);

		long GetDataLen(Pointer media);

		int IsMediaDataFinish(Pointer media);

		void DestroySdk(Pointer sdk);

	}

}
