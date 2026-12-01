package com.prizm.campaign;

import com.prizm.campaign.dto.RedeemResponse;
import com.prizm.campaign.model.Campaign;
import com.prizm.campaign.model.Voucher;
import com.prizm.campaign.repository.CampaignRepository;
import com.prizm.campaign.repository.RedemptionRepository;
import com.prizm.campaign.repository.VoucherRepository;
import com.prizm.campaign.service.VoucherService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Per-user redemption limit tests. Each test builds its own campaign and
 * vouchers (ids from 1000 up) so they don't touch the seed data or each other.
 */
@SpringBootTest
class RedemptionLimitTest {

    private static final String LIMIT_MSG = "User redemption limit reached for this campaign";
    private static final AtomicLong IDS = new AtomicLong(1000);

    @Autowired private VoucherService voucherService;
    @Autowired private CampaignRepository campaignRepository;
    @Autowired private VoucherRepository voucherRepository;
    @Autowired private RedemptionRepository redemptionRepository;

    /** Creates an active campaign with the given limit and voucher count; returns voucher codes. */
    private List<String> campaignWithVouchers(Integer limit, int voucherCount) {
        Campaign c = new Campaign();
        c.setId(IDS.incrementAndGet());
        c.setName("Test campaign " + c.getId());
        c.setClientCode("TEST");
        c.setTotalStock(voucherCount);
        c.setRemainingStock(voucherCount);
        c.setActive(true);
        if (limit != null) {
            c.setMaxRedemptionsPerUser(limit);
        }
        campaignRepository.save(c);

        List<String> codes = new ArrayList<>();
        for (int i = 0; i < voucherCount; i++) {
            Voucher v = new Voucher();
            v.setId(IDS.incrementAndGet());
            v.setCampaignId(c.getId());
            v.setCode("T" + c.getId() + "-" + i);
            v.setStatus("ACTIVE");
            voucherRepository.save(v);
            codes.add(v.getCode());
        }
        return codes;
    }

    private long campaignIdOf(String code) {
        return voucherRepository.findByCode(code).getCampaignId();
    }

    @Test
    void newCampaignDefaultsToLimitOfTwo() {
        List<String> codes = campaignWithVouchers(null, 3);

        assertEquals("OK", voucherService.redeem(codes.get(0), "default-user").getResult());
        assertEquals("OK", voucherService.redeem(codes.get(1), "default-user").getResult());

        RedeemResponse third = voucherService.redeem(codes.get(2), "default-user");
        assertEquals("FAILED", third.getResult());
        assertEquals(LIMIT_MSG, third.getMessage());
    }

    @Test
    void limitOfOneBlocksSecondRedemption() {
        List<String> codes = campaignWithVouchers(1, 2);

        assertEquals("OK", voucherService.redeem(codes.get(0), "one-user").getResult());

        RedeemResponse second = voucherService.redeem(codes.get(1), "one-user");
        assertEquals("FAILED", second.getResult());
        assertEquals(LIMIT_MSG, second.getMessage());
    }

    @Test
    void customLimitOfThreeAllowsThreeThenRejects() {
        List<String> codes = campaignWithVouchers(3, 4);

        for (int i = 0; i < 3; i++) {
            assertEquals("OK", voucherService.redeem(codes.get(i), "three-user").getResult());
        }
        RedeemResponse fourth = voucherService.redeem(codes.get(3), "three-user");
        assertEquals("FAILED", fourth.getResult());
        assertEquals(LIMIT_MSG, fourth.getMessage());
    }

    @Test
    void rejectedRedemptionLeavesVoucherAndStockUntouched() {
        List<String> codes = campaignWithVouchers(1, 2);
        voucherService.redeem(codes.get(0), "untouched-user");

        voucherService.redeem(codes.get(1), "untouched-user");

        assertEquals("ACTIVE", voucherRepository.findByCode(codes.get(1)).getStatus());
        assertEquals(1, campaignRepository.findById(campaignIdOf(codes.get(1))).get().getRemainingStock());
    }

    @Test
    void otherUsersAreNotAffected() {
        List<String> codes = campaignWithVouchers(1, 2);

        assertEquals("OK", voucherService.redeem(codes.get(0), "alice").getResult());
        assertEquals("OK", voucherService.redeem(codes.get(1), "bob").getResult());
    }

    @Test
    void limitIsPerCampaign() {
        List<String> campaignA = campaignWithVouchers(1, 2);
        List<String> campaignB = campaignWithVouchers(1, 1);

        assertEquals("OK", voucherService.redeem(campaignA.get(0), "multi-user").getResult());
        assertEquals("FAILED", voucherService.redeem(campaignA.get(1), "multi-user").getResult());
        assertEquals("OK", voucherService.redeem(campaignB.get(0), "multi-user").getResult());
    }

    @Test
    void voidedVoucherStillCountsTowardsLimit() {
        List<String> codes = campaignWithVouchers(1, 2);
        voucherService.redeem(codes.get(0), "void-user");
        voucherService.voidVoucher(codes.get(0));

        RedeemResponse res = voucherService.redeem(codes.get(1), "void-user");
        assertEquals("FAILED", res.getResult());
        assertEquals(LIMIT_MSG, res.getMessage());
    }

    @Test
    void concurrentRedemptionsBySameUserCannotExceedLimit() throws Exception {
        int attempts = 10;
        List<String> codes = campaignWithVouchers(2, attempts);
        long campaignId = campaignIdOf(codes.get(0));

        ExecutorService pool = Executors.newFixedThreadPool(attempts);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<RedeemResponse>> results = new ArrayList<>();
        for (String code : codes) {
            Callable<RedeemResponse> task = () -> {
                start.await();
                return voucherService.redeem(code, "racer");
            };
            results.add(pool.submit(task));
        }
        start.countDown();

        int ok = 0;
        for (Future<RedeemResponse> f : results) {
            if ("OK".equals(f.get(30, TimeUnit.SECONDS).getResult())) {
                ok++;
            }
        }
        pool.shutdown();

        assertEquals(2, ok);
        assertEquals(2, redemptionRepository.countByCampaignIdAndUserId(campaignId, "racer"));
        assertEquals(attempts - 2, campaignRepository.findById(campaignId).get().getRemainingStock());
    }
}
