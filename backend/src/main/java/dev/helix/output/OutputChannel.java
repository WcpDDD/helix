package dev.helix.output;

import java.util.List;

/** 任务结果的一条出口。现在只有企微，后面可以再加别的实现。 */
public interface OutputChannel {

	String id();

	String label();

	String emptyNote();

	List<Target> targets();

	/** 把正文推到这些目标。没配目标时调用方不会进来。返回一句给人看的结果。 */
	String push(List<String> targetIds, String text);

	record Target(String id, String name) {
	}

}
