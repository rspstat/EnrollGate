package com.enrollgate.enrollment.repository;

import com.enrollgate.enrollment.domain.Enrollment;
import com.enrollgate.enrollment.domain.EnrollmentStatus;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface EnrollmentRepository extends JpaRepository<Enrollment, Long> {

    boolean existsByUserIdAndCourseIdAndStatus(Long userId, Long courseId, EnrollmentStatus status);

    boolean existsByUserIdAndCourseId(Long userId, Long courseId);

    Optional<Enrollment> findByUserIdAndCourseIdAndStatus(Long userId, Long courseId, EnrollmentStatus status);

    List<Enrollment> findAllByUserIdOrderByEnrolledAtDesc(Long userId);

    /** 엔티티를 영속성 컨텍스트에 올리지 않고 과목 ID만 읽는다 — 과목 잠금을 잡기 전에 쓰기 위한 조회. */
    @Query("select e.courseId from Enrollment e where e.id = :id and e.userId = :userId")
    Optional<Long> findCourseIdByIdAndUserId(@Param("id") Long id, @Param("userId") Long userId);
}
