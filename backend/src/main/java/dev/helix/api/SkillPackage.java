package dev.helix.api;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 把 classpath 上的 helix-openapi skill 和当前 OpenAPI 文档打成符合 skill 标准的 zip。
 */
@Component
public class SkillPackage {

	static final String DIRECTORY = "helix-openapi";

	private static final JsonMapper JSON = new JsonMapper();

	private static final Pattern NAME = Pattern.compile("^[a-z0-9]+(?:-[a-z0-9]+)*$");

	private static final Pattern LINK = Pattern.compile("]\\(([^)\\s]+)");

	private static final int MAX_NAME = 64;

	private static final int MAX_DESCRIPTION = 1024;

	private static final int MAX_BODY_LINES = 500;

	private static final String ROOT = "skills/" + DIRECTORY + "/";

	public byte[] zip(JsonNode openapi) {
		if (openapi == null || !openapi.isObject()) {
			throw new IllegalArgumentException("OpenAPI 文档是空的。");
		}
		Map<String, byte[]> files = readSkill();
		try {
			files.put("references/openapi.json", JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(openapi));
		}
		catch (Exception exception) {
			throw new IllegalStateException("OpenAPI 没有写入 skill。", exception);
		}
		return pack(files);
	}

	static byte[] pack(Map<String, byte[]> files) {
		Checked skill = check(files);
		List<String> names = new ArrayList<>(files.keySet());
		names.sort(Comparator.comparing((String name) -> !"SKILL.md".equals(name)).thenComparing(name -> name));
		ByteArrayOutputStream buffer = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(buffer, StandardCharsets.UTF_8)) {
			for (String name : names) {
				ZipEntry entry = new ZipEntry(skill.name() + "/" + name);
				zip.putNextEntry(entry);
				zip.write(files.get(name));
				zip.closeEntry();
			}
		}
		catch (IOException exception) {
			throw new IllegalStateException("skill zip 没有打成。", exception);
		}
		return buffer.toByteArray();
	}

	private static Map<String, byte[]> readSkill() {
		Map<String, byte[]> files = new LinkedHashMap<>();
		try {
			Resource[] resources = new PathMatchingResourcePatternResolver().getResources("classpath*:" + ROOT + "**");
			for (Resource resource : resources) {
				if (!resource.isReadable()) {
					continue;
				}
				String relative = relative(resource);
				if (relative == null || relative.isBlank()) {
					continue;
				}
				byte[] bytes = resource.getContentAsByteArray();
				byte[] existing = files.putIfAbsent(relative, bytes);
				if (existing != null && !java.util.Arrays.equals(existing, bytes)) {
					throw new IllegalArgumentException("skill 里有两份不一样的 " + relative + "。");
				}
			}
		}
		catch (IOException exception) {
			throw new IllegalStateException("skill 文件没有读到。", exception);
		}
		if (!files.containsKey("SKILL.md")) {
			throw new IllegalArgumentException("缺少 SKILL.md。");
		}
		return files;
	}

	private static String relative(Resource resource) throws IOException {
		String external = resource.getURL().toExternalForm();
		int at = external.indexOf(ROOT);
		if (at < 0) {
			return null;
		}
		String raw = external.substring(at + ROOT.length());
		if (raw.isBlank() || raw.endsWith("/")) {
			return null;
		}
		String decoded = raw.indexOf('%') >= 0 ? URLDecoder.decode(raw, StandardCharsets.UTF_8) : raw;
		return decoded.replace('\\', '/');
	}

	private static Checked check(Map<String, byte[]> files) {
		if (files == null || !files.containsKey("SKILL.md")) {
			throw new IllegalArgumentException("缺少 SKILL.md。");
		}
		for (String path : files.keySet()) {
			checkPath(path);
		}
		String text = new String(files.get("SKILL.md"), StandardCharsets.UTF_8);
		Frontmatter frontmatter = frontmatter(text);
		if (frontmatter.name().length() > MAX_NAME || !NAME.matcher(frontmatter.name()).matches()) {
			throw new IllegalArgumentException("name 要用小写字母、数字和连字符，并且不超过 64 个字符。");
		}
		if (!DIRECTORY.equals(frontmatter.name())) {
			throw new IllegalArgumentException("name 要是 " + DIRECTORY + "。");
		}
		if (frontmatter.description().isBlank()) {
			throw new IllegalArgumentException("description 要写明这个 skill 做什么、什么时候用。");
		}
		if (frontmatter.description().length() > MAX_DESCRIPTION) {
			throw new IllegalArgumentException("description 最长 1024 个字符。");
		}
		if (startsWithPerson(frontmatter.description())) {
			throw new IllegalArgumentException("description 要用第三人称。");
		}
		if (frontmatter.bodyLines() >= MAX_BODY_LINES) {
			throw new IllegalArgumentException("SKILL.md 正文要少于 500 行。");
		}
		for (Map.Entry<String, byte[]> file : files.entrySet()) {
			if (!file.getKey().endsWith(".md")) {
				continue;
			}
			String markdown = new String(file.getValue(), StandardCharsets.UTF_8);
			for (String link : links(markdown)) {
				String resolved = resolve(file.getKey(), link);
				if (resolved == null) {
					continue;
				}
				checkPath(resolved);
				if (!files.containsKey(resolved)) {
					throw new IllegalArgumentException("链接的文件不存在：" + resolved + "。");
				}
			}
		}
		return new Checked(frontmatter.name());
	}

	private static void checkPath(String path) {
		if (path == null || path.isBlank()) {
			throw new IllegalArgumentException("skill 里有空路径。");
		}
		if (path.indexOf('\\') >= 0) {
			throw new IllegalArgumentException("路径要用正斜杠。");
		}
		if (path.startsWith("/") || path.contains(":")) {
			throw new IllegalArgumentException("路径要留在 skill 目录里。");
		}
		int slashes = 0;
		for (String part : path.split("/")) {
			if (part.isEmpty() || ".".equals(part) || "..".equals(part)) {
				throw new IllegalArgumentException("路径要留在 skill 目录里。");
			}
			slashes++;
		}
		if (slashes > 2) {
			throw new IllegalArgumentException("引用文件只能放在 skill 根目录或下一层。");
		}
	}

	private static Frontmatter frontmatter(String text) {
		String[] lines = text.split("\n", -1);
		if (lines.length < 4 || !"---".equals(lines[0].trim())) {
			throw new IllegalArgumentException("SKILL.md 开头要有 frontmatter。");
		}
		String name = null;
		String description = null;
		int close = -1;
		for (int index = 1; index < lines.length; index++) {
			String line = lines[index].trim();
			if ("---".equals(line)) {
				close = index;
				break;
			}
			if (line.isEmpty()) {
				continue;
			}
			if (line.startsWith("name:")) {
				name = line.substring("name:".length()).trim();
				continue;
			}
			if (line.startsWith("description:")) {
				description = line.substring("description:".length()).trim();
				continue;
			}
			throw new IllegalArgumentException("frontmatter 只保留 name 和 description。");
		}
		if (close < 0 || name == null || description == null) {
			throw new IllegalArgumentException("frontmatter 要有 name 和 description。");
		}
		int bodyLines = 0;
		for (int index = close + 1; index < lines.length; index++) {
			bodyLines++;
		}
		if (bodyLines > 0 && lines[lines.length - 1].isEmpty()) {
			bodyLines--;
		}
		return new Frontmatter(name, description, bodyLines);
	}

	private static boolean startsWithPerson(String description) {
		String folded = description.stripLeading().toLowerCase();
		return folded.startsWith("我") || folded.startsWith("你") || folded.startsWith("i ") || folded.startsWith("you ");
	}

	private static List<String> links(String markdown) {
		List<String> found = new ArrayList<>();
		boolean fenced = false;
		for (String line : markdown.split("\n", -1)) {
			String trimmed = line.stripLeading();
			if (trimmed.startsWith("```")) {
				fenced = !fenced;
				continue;
			}
			if (fenced) {
				continue;
			}
			Matcher matcher = LINK.matcher(line);
			while (matcher.find()) {
				found.add(matcher.group(1));
			}
		}
		return found;
	}

	private static String resolve(String from, String link) {
		String target = link;
		int hash = target.indexOf('#');
		if (hash >= 0) {
			target = target.substring(0, hash);
		}
		int query = target.indexOf('?');
		if (query >= 0) {
			target = target.substring(0, query);
		}
		if (target.isBlank()) {
			return null;
		}
		if (target.startsWith("http://") || target.startsWith("https://") || target.startsWith("mailto:")) {
			return null;
		}
		if (target.indexOf('\\') >= 0 || target.startsWith("/")) {
			throw new IllegalArgumentException("链接要留在 skill 目录里：" + link + "。");
		}
		String base = from.contains("/") ? from.substring(0, from.lastIndexOf('/') + 1) : "";
		List<String> parts = new ArrayList<>();
		for (String part : (base + target).split("/")) {
			if (part.isEmpty() || ".".equals(part)) {
				continue;
			}
			if ("..".equals(part)) {
				throw new IllegalArgumentException("链接要留在 skill 目录里：" + link + "。");
			}
			parts.add(part);
		}
		return String.join("/", parts);
	}

	private record Checked(String name) {
	}

	private record Frontmatter(String name, String description, int bodyLines) {
	}

}
