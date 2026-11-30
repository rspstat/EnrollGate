package com.enrollgate.user.service;

import com.enrollgate.common.security.JwtTokenProvider;
import com.enrollgate.user.domain.User;
import com.enrollgate.user.domain.UserRole;
import com.enrollgate.user.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwtTokenProvider;

    /**
     * 의도적으로 트랜잭션을 걸지 않는다. 저장은 리포지토리의 트랜잭션 하나로 끝나고 중복의 최종 방어선은 DB 유니크
     * 제약이다. 제약에 걸린 트랜잭션 안에서는 PostgreSQL이 추가 조회를 거부하므로, 어느 값이 겹쳤는지는 그 트랜잭션이
     * 끝난 뒤에 확인해야 한다. (느린 비밀번호 해시 동안 DB 커넥션을 붙잡지 않는 효과도 있다.)
     */
    public Long signup(String email, String rawPassword, String name, String studentNumber) {
        rejectDuplicates(email, studentNumber);

        User user = User.builder()
                .email(email)
                .passwordHash(passwordEncoder.encode(rawPassword))
                .name(name)
                .studentNumber(studentNumber)
                .role(UserRole.STUDENT)
                .build();

        try {
            return userRepository.save(user).getId();
        } catch (DataIntegrityViolationException ex) {
            // 같은 값의 가입 요청이 사전 확인을 함께 통과한 경우: 먼저 커밋된 쪽을 확인해 409로 알린다
            rejectDuplicates(email, studentNumber);
            throw ex;
        }
    }

    private void rejectDuplicates(String email, String studentNumber) {
        if (userRepository.existsByEmail(email)) {
            throw new DuplicateEmailException(email);
        }
        if (userRepository.existsByStudentNumber(studentNumber)) {
            throw new DuplicateStudentNumberException(studentNumber);
        }
    }

    @Transactional(readOnly = true)
    public String login(String email, String rawPassword) {
        User user = userRepository.findByEmail(email)
                .orElseThrow(InvalidCredentialsException::new);

        if (!passwordEncoder.matches(rawPassword, user.getPasswordHash())) {
            throw new InvalidCredentialsException();
        }

        return jwtTokenProvider.createAccessToken(user.getId(), user.getRole().name());
    }
}
