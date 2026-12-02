package scdy.couponservice.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import scdy.couponservice.entity.Coupon;
import scdy.couponservice.enums.CouponType;
import scdy.couponservice.enums.DiscountType;
import scdy.couponservice.exception.CouponAmountErrorException;
import scdy.couponservice.repository.CouponRepository;
import scdy.couponservice.repository.UserCouponRepository;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongUnaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;

// 행 락 동작은 MySQL에서만 확인할 수 있어, 접속 정보(TRIPLAN_MYSQL_URL 등)가 있을 때만 실행한다.
@SpringBootTest(properties = {"eureka.client.enabled=false", "spring.jpa.hibernate.ddl-auto=create-drop"})
@EnabledIfEnvironmentVariable(named = "COUPON_CONCURRENCY_TEST", matches = "true")
class CouponIssueConcurrencyTest {

    @Autowired CouponService couponService;
    @Autowired CouponRepository couponRepository;
    @Autowired UserCouponRepository userCouponRepository;

    @Test
    void doesNotOverIssueAndDoesNotFailNormalRequests() throws Exception {
        Long couponId = createCoupon(100);

        assertEquals(100, issueConcurrently(couponId, 120, i -> i + 1));
        assertEquals(0, couponRepository.findById(couponId).orElseThrow().getCouponAmountRemaining());
        assertEquals(100, userCouponRepository.count());
    }

    @Test
    void issuesOnlyOncePerUser() throws Exception {
        Long couponId = createCoupon(100);

        assertEquals(1, issueConcurrently(couponId, 100, i -> 1L));
        assertEquals(99, couponRepository.findById(couponId).orElseThrow().getCouponAmountRemaining());
    }

    private Long createCoupon(int amount) {
        userCouponRepository.deleteAll();
        return couponRepository.save(Coupon.builder()
                .couponName("test").couponCode(1L)
                .couponType(CouponType.LIMITED).discountType(DiscountType.AMOUNT)
                .issueDate(LocalDate.now()).expiryDate(LocalDate.now().plusDays(1))
                .available(true).couponMinimum(0).couponMaximum(0).discountPrice(1)
                .couponAmountTotal(amount).couponAmountRemaining(amount)
                .build()).getCouponId();
    }

    // 거절(소진 · 이미 보유) 외의 예외는 get()에서 테스트 실패로 이어진다.
    private int issueConcurrently(Long couponId, int requests, LongUnaryOperator userId) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(requests);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger issued = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < requests; i++) {
            long user = userId.applyAsLong(i);
            futures.add(pool.submit(() -> {
                start.await();
                try {
                    couponService.issueCoupon(couponId, "USER", user);
                    issued.incrementAndGet();
                } catch (CouponAmountErrorException expected) {
                    // 정상 거절
                }
                return null;
            }));
        }
        start.countDown();
        try {
            for (Future<?> future : futures) {
                future.get();
            }
        } finally {
            pool.shutdown();
        }
        return issued.get();
    }
}
