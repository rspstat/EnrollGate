-- KEYS[1] = 과목별 신청 인원 카운터 키
--
-- 카운터가 있고 0보다 클 때만 1 감소시킨다. 없는 키를 DECR하면 -1부터 시작해 정원보다 많이 통과시키게 되므로
-- 키를 새로 만들지 않는다(없는 키는 다음 예약 때 DB 값으로 시딩된다).
--
-- 반환값: 감소 후 값, 감소하지 않았으면 -1
local value = redis.call('GET', KEYS[1])
if value and tonumber(value) > 0 then
    return redis.call('DECR', KEYS[1])
end
return -1
