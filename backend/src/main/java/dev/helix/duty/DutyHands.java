package dev.helix.duty;

import java.nio.file.Path;
import java.util.List;

interface DutyHands {

	String ask(String system, String message, List<String> skills, Path workspace);

	String judge(String system, String message, List<String> skills, Path workspace);

}
