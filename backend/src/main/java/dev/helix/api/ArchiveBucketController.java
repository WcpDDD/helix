package dev.helix.api;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import dev.helix.auth.AuthController;
import dev.helix.auth.GitlabUser;
import dev.helix.wecom.WecomRoomEntity;
import dev.helix.wecom.WecomRoomRepository;
import dev.helix.wecom.archive.WecomArchiveCatalog;
import dev.helix.wecom.archive.WecomArchiveCatalog.Bucket;
import dev.helix.wecom.archive.WecomArchiveMessages;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import jakarta.servlet.http.HttpSession;

@RestController
@RequestMapping("/api/archive/buckets")
public class ArchiveBucketController {

	private final WecomArchiveCatalog archive;

	private final WecomRoomRepository rooms;

	public ArchiveBucketController(WecomArchiveCatalog archive, WecomRoomRepository rooms) {
		this.archive = archive;
		this.rooms = rooms;
	}

	@GetMapping
	public List<BucketView> list(HttpSession session) {
		requireUser(session);
		Map<String, String> names = new java.util.HashMap<>();
		for (WecomRoomEntity room : rooms.findAll()) {
			if (!room.getName().isBlank()) {
				names.put(room.getChatId(), room.getName());
			}
		}
		List<BucketView> listed = new ArrayList<>();
		for (Bucket bucket : archive.buckets()) {
			listed.add(new BucketView(bucket.key(), bucket.kind(), label(bucket, names), bucket.messages(),
					bucket.latest() <= 0 ? "" : WecomArchiveMessages.sentAt(bucket.latest())));
		}
		return listed;
	}

	@ExceptionHandler(ResponseStatusException.class)
	ResponseEntity<Map<String, String>> failed(ResponseStatusException exception) {
		String message = exception.getReason();
		if (message == null || message.isBlank()) {
			message = "请求没有通过。";
		}
		return ResponseEntity.status(exception.getStatusCode()).body(Map.of("message", message));
	}

	private static String label(Bucket bucket, Map<String, String> names) {
		if ("room".equals(bucket.kind()) && bucket.key().startsWith("room:")) {
			String name = names.get(bucket.key().substring("room:".length()));
			if (name != null && !name.isBlank()) {
				return name;
			}
		}
		if (bucket.key().startsWith("dm:")) {
			return "私聊 " + bucket.key().substring("dm:".length());
		}
		return bucket.key();
	}

	private static GitlabUser requireUser(HttpSession session) {
		if (session == null || !(session.getAttribute(AuthController.SESSION_USER) instanceof GitlabUser user)) {
			throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
		}
		return user;
	}

	public record BucketView(String key, String kind, String name, long messages, String latestAt) {
	}

}
