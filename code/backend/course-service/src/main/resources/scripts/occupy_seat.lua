-- KEYS[1] = 과목별 신청 인원 카운터 키
--
-- 정원 확인이 이미 DB에서 끝난 점유(대기자 승격)를 반영한다. 카운터가 없으면 만들지 않는다
-- (다음 예약 때 DB 값으로 시딩된다).
--
-- 반환값: 증가 후 값, 카운터가 없으면 -1
if redis.call('EXISTS', KEYS[1]) == 1 then
    return redis.call('INCR', KEYS[1])
end
return -1
