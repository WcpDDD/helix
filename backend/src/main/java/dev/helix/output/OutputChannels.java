package dev.helix.output;

import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Service;

@Service
public class OutputChannels {

	private final List<OutputChannel> channels;

	public OutputChannels(List<OutputChannel> channels) {
		this.channels = channels;
	}

	public List<OutputChannel> all() {
		return channels;
	}

	public OutputChannel find(String id) {
		if (id == null || id.isBlank()) {
			return null;
		}
		for (OutputChannel channel : channels) {
			if (channel.id().equals(id)) {
				return channel;
			}
		}
		return null;
	}

	public String deliver(String channelId, List<String> targetIds, String text) {
		if (channelId == null || channelId.isBlank() || targetIds == null || targetIds.isEmpty()) {
			return "";
		}
		OutputChannel channel = find(channelId);
		if (channel == null) {
			return "没有这个输出渠道。";
		}
		String body = text == null ? "" : text.strip();
		if (body.isEmpty()) {
			return "";
		}
		return channel.push(targetIds, body);
	}

	public List<ChannelView> describe() {
		List<ChannelView> views = new ArrayList<>();
		for (OutputChannel channel : channels) {
			List<OutputChannel.Target> targets = channel.targets();
			views.add(new ChannelView(channel.id(), channel.label(), targets.isEmpty() ? channel.emptyNote() : "", targets));
		}
		return views;
	}

	public record ChannelView(String id, String label, String note, List<OutputChannel.Target> targets) {
	}

}
