package dev.helix.wecom;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

public interface WecomRoomRepository extends JpaRepository<WecomRoomEntity, String> {

	List<WecomRoomEntity> findAllByOrderBySeenAtDesc();

}
