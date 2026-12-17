package dev.helix.worker;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** 把浏览器的 /code/{issue}/ 转到这张 issue 的编辑器。没有令牌的请求不转发。 */
public final class CodeProxy implements AutoCloseable {

	private final CodeDesk desk;

	private final ServerSocket server;

	private final Thread accept;

	private volatile boolean closed;

	public CodeProxy(CodeDesk desk, InetAddress address, int port) throws IOException {
		this.desk = desk;
		this.server = new ServerSocket();
		this.server.setReuseAddress(true);
		this.server.bind(new InetSocketAddress(address, port));
		this.accept = new Thread(this::loop, "helix-code");
		this.accept.setDaemon(true);
		this.accept.start();
	}

	public int port() {
		return server.getLocalPort();
	}

	@Override
	public void close() {
		closed = true;
		try {
			server.close();
		}
		catch (IOException exception) {
			// 停掉监听即可。
		}
	}

	private void loop() {
		while (!closed) {
			try {
				Socket client = server.accept();
				Thread.startVirtualThread(() -> serve(client));
			}
			catch (IOException exception) {
				if (!closed) {
					return;
				}
			}
		}
	}

	private void serve(Socket client) {
		try (client) {
			client.setSoTimeout(15000);
			InputStream in = client.getInputStream();
			OutputStream out = client.getOutputStream();
			byte[] head = readHead(in);
			if (head == null) {
				return;
			}
			String text = new String(head, StandardCharsets.ISO_8859_1);
			int issue = issue(text);
		CodeDesk.Session session = issue <= 0 ? null : desk.session(issue);
		String token = cookie(text, "helix-code");
		if (session == null || token.isEmpty() || !token.equals(session.token)) {
			write(out, denied(issue));
			return;
		}
			boolean websocket = upgrade(text);
			byte[] body = websocket ? new byte[0] : readExactly(in, length(text));
			try (Socket upstream = new Socket()) {
				upstream.connect(new InetSocketAddress("127.0.0.1", session.port), 3000);
				upstream.setSoTimeout(websocket ? 0 : 15000);
				OutputStream up = upstream.getOutputStream();
				up.write(rewrite(text, issue, session.port, websocket).getBytes(StandardCharsets.ISO_8859_1));
				up.write(body);
				up.flush();
				if (websocket) {
					client.setSoTimeout(0);
					splice(client, upstream);
					return;
				}
				InputStream back = upstream.getInputStream();
				byte[] responseHead = readHead(back);
				if (responseHead == null) {
					return;
				}
				out.write(responseHead);
				int responseLength = length(new String(responseHead, StandardCharsets.ISO_8859_1));
				if (responseLength > 0) {
					out.write(readExactly(back, responseLength));
				}
				else {
					back.transferTo(out);
				}
			}
		}
		catch (IOException exception) {
			// 浏览器断开或编辑器停了，这一次请求结束。
		}
	}

	private static void splice(Socket client, Socket upstream) throws IOException {
		Thread copy = new Thread(() -> transfer(upstream, client), "helix-code-up");
		copy.setDaemon(true);
		copy.start();
		transfer(client, upstream);
		try {
			copy.join(2000);
		}
		catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
		}
	}

	private static void transfer(Socket from, Socket to) {
		try {
			from.getInputStream().transferTo(to.getOutputStream());
			to.shutdownOutput();
		}
		catch (IOException exception) {
			try {
				to.close();
			}
			catch (IOException ignored) {
				// 对端已经结束。
			}
		}
	}

	static int issue(String head) {
		int start = head.indexOf(' ');
		int end = head.indexOf(' ', start + 1);
		if (start < 0 || end < 0) {
			return -1;
		}
		String path = head.substring(start + 1, end);
		int query = path.indexOf('?');
		if (query >= 0) {
			path = path.substring(0, query);
		}
		if (!path.startsWith("/code/")) {
			return -1;
		}
		int slash = path.indexOf('/', "/code/".length());
		String number = slash < 0 ? path.substring("/code/".length()) : path.substring("/code/".length(), slash);
		try {
			int issue = Integer.parseInt(number);
			return issue > 0 ? issue : -1;
		}
		catch (NumberFormatException exception) {
			return -1;
		}
	}

	static String cookie(String head, String name) {
		String prefix = name + "=";
		for (String line : head.split("\r\n")) {
			if (!line.toLowerCase(Locale.ROOT).startsWith("cookie:")) {
				continue;
			}
			for (String part : line.substring(line.indexOf(':') + 1).split(";")) {
				String value = part.strip();
				if (value.startsWith(prefix)) {
					return value.substring(prefix.length());
				}
			}
		}
		return "";
	}

	private static boolean upgrade(String head) {
		return head.toLowerCase(Locale.ROOT).contains("\r\nupgrade: websocket");
	}

	private static int length(String head) {
		for (String line : head.split("\r\n")) {
			if (line.toLowerCase(Locale.ROOT).startsWith("content-length:")) {
				try {
					return Integer.parseInt(line.substring(line.indexOf(':') + 1).strip());
				}
				catch (NumberFormatException exception) {
					return 0;
				}
			}
		}
		return 0;
	}

	static String strip(String target, int issue) {
		String path = target;
		String query = "";
		int mark = target.indexOf('?');
		if (mark >= 0) {
			path = target.substring(0, mark);
			query = target.substring(mark);
		}
		String prefix = "/code/" + issue;
		if (path.equals(prefix)) {
			return "/" + query;
		}
		if (path.startsWith(prefix + "/")) {
			String rest = path.substring(prefix.length());
			return (rest.isEmpty() ? "/" : rest) + query;
		}
		return "/" + query;
	}

	private static String rewrite(String head, int issue, int port, boolean websocket) {
		StringBuilder next = new StringBuilder();
		boolean first = true;
		for (String line : head.split("\r\n", -1)) {
			if (line.isEmpty() && !first) {
				break;
			}
			String lower = line.toLowerCase(Locale.ROOT);
			if (lower.startsWith("host:") || lower.startsWith("connection:")) {
				continue;
			}
			if (first) {
				int start = line.indexOf(' ');
				int end = line.lastIndexOf(' ');
				if (start > 0 && end > start) {
					line = line.substring(0, start + 1) + strip(line.substring(start + 1, end), issue) + line.substring(end);
				}
			}
			if (!next.isEmpty()) {
				next.append("\r\n");
			}
			next.append(line);
			first = false;
		}
		next.append("\r\nHost: 127.0.0.1:").append(port);
		next.append(websocket ? "\r\nConnection: Upgrade\r\n\r\n" : "\r\nConnection: close\r\n\r\n");
		return next.toString();
	}

	private static byte[] readHead(InputStream in) throws IOException {
		byte[] buffer = new byte[65536];
		int size = 0;
		while (size < buffer.length) {
			int read = in.read(buffer, size, 1);
			if (read < 0) {
				return null;
			}
			size += read;
			if (size >= 4 && buffer[size - 4] == '\r' && buffer[size - 3] == '\n' && buffer[size - 2] == '\r'
					&& buffer[size - 1] == '\n') {
				byte[] head = new byte[size];
				System.arraycopy(buffer, 0, head, 0, size);
				return head;
			}
		}
		return null;
	}

	private static byte[] readExactly(InputStream in, int length) throws IOException {
		if (length <= 0) {
			return new byte[0];
		}
		byte[] body = in.readNBytes(length);
		if (body.length != length) {
			throw new IOException("请求没有读全。");
		}
		return body;
	}

	private static void write(OutputStream out, String text) throws IOException {
		out.write(text.getBytes(StandardCharsets.UTF_8));
		out.flush();
	}

	private static String denied(int issue) {
		String back = issue > 0 ? "/tasks/" + issue : "/tasks";
		String body = """
				<!doctype html><html lang="zh"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1"><title>在线编辑器</title></head>
				<body style="font:15px/1.6 system-ui, sans-serif; margin:0; min-height:100vh; display:grid; place-items:center; background:#f6f7f9; color:#333">
				<main style="max-width:440px; padding:28px 32px; background:#fff; border:1px solid #e5e7eb; border-radius:12px">
				<h1 style="font-size:17px; margin:0 0 8px">在线编辑器会话已经结束</h1>
				<p style="margin:0 0 16px; color:#666">会话过期，或还没有打开过。回到任务页重新点「看代码」。</p>
				<p style="margin:0"><a href="%s" style="color:#0b7285">回到任务</a></p>
				</main></body></html>
				""".formatted(back);
		byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
		return "HTTP/1.1 401 Unauthorized\r\nContent-Type: text/html; charset=utf-8\r\nConnection: close\r\nContent-Length: "
				+ bytes.length + "\r\n\r\n" + body;
	}

}
