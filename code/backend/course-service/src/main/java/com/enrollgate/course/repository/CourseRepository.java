package com.enrollgate.course.repository;

import com.enrollgate.course.domain.Course;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CourseRepository extends JpaRepository<Course, Long> {

    /**
     * 동시성 제어(방식 A, 비관적 락): SELECT ... FOR UPDATE로 행 잠금 후 정원 카운터를 안전하게 갱신하기 위한 조회.
     * 반드시 트랜잭션 안에서 호출해야 락이 유지된다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from Course c where c.id = :id")
    Optional<Course> findByIdForUpdate(@Param("id") Long id);

    /**
     * 동시성 제어(방식 B, Redis 원자 연산): Redis EVAL이 먼저 정원을 확인하므로 앞선 SELECT 없이 UPDATE 한 번으로
     * 반영한다. 정원 조건을 UPDATE에도 걸어 Redis 카운터가 어긋나도 DB에서는 정원을 넘지 않게 한다.
     *
     * @return 증가시켰으면 1, 이미 정원이 찼으면 0
     */
    @Modifying
    @Query("update Course c set c.currentEnrolledCount = c.currentEnrolledCount + 1 "
            + "where c.id = :id and c.currentEnrolledCount < c.capacity")
    int incrementEnrolledCountIfAvailable(@Param("id") Long id);

    List<Course> findBySemesterAndDepartment(String semester, String department);

    List<Course> findBySemester(String semester);

    List<Course> findByDepartment(String department);
}
