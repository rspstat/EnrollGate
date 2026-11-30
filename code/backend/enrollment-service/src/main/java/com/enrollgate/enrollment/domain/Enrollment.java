package com.enrollgate.enrollment.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import java.time.LocalDateTime;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * user, course 패키지의 엔티티를 직접 참조하지 않고 ID만 보관한다.
 * 도메인 패키지 간에는 인터페이스/이벤트로만 통신한다는 모듈 경계 원칙(CLAUDE.md)에 따른 것으로,
 * 3단계에서 Enrollment Service를 분리할 때 그대로 서비스 간 참조 방식이 된다.
 */
@Entity
// 운영 스키마(Flyway V1)의 유니크 제약을 선언해, 스키마를 엔티티에서 생성하는 H2 테스트에도 같은 제약이 걸리게 한다
@Table(name = "enrollments", uniqueConstraints =
        @UniqueConstraint(name = "uq_enrollments_user_course", columnNames = {"user_id", "course_id"}))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Enrollment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(name = "course_id", nullable = false)
    private Long courseId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private EnrollmentStatus status;

    @Column(name = "enrolled_at", nullable = false)
    private LocalDateTime enrolledAt;

    @Column(name = "cancelled_at")
    private LocalDateTime cancelledAt;

    @Builder
    public Enrollment(Long userId, Long courseId) {
        this.userId = userId;
        this.courseId = courseId;
        this.status = EnrollmentStatus.ENROLLED;
    }

    public void cancel() {
        if (this.status == EnrollmentStatus.CANCELLED) {
            throw new IllegalStateException("이미 취소된 신청입니다: enrollmentId=" + id);
        }
        this.status = EnrollmentStatus.CANCELLED;
        this.cancelledAt = LocalDateTime.now();
    }

    @PrePersist
    private void onCreate() {
        this.enrolledAt = LocalDateTime.now();
    }
}
