import com.hzflow.coloros.RateCatalog;

public class RateCatalogTest {
    private static int passed = 0;
    private static int failed = 0;

    private static void eq(String name, Object expected, Object actual) {
        if (expected.equals(actual)) {
            passed++;
        } else {
            failed++;
            System.err.println("FAIL " + name + ": expected=" + expected + " actual=" + actual);
        }
    }

    public static void main(String[] args) {
        // Normalization of panel-reported near-integer rates
        eq("norm 59 -> 60", 60, RateCatalog.normalizeHz(59));
        eq("norm 60 -> 60", 60, RateCatalog.normalizeHz(60));
        eq("norm 61 -> 60", 60, RateCatalog.normalizeHz(61));
        eq("norm 89 -> 90", 90, RateCatalog.normalizeHz(89));
        eq("norm 90 -> 90", 90, RateCatalog.normalizeHz(90));
        eq("norm 119 -> 120", 120, RateCatalog.normalizeHz(119));
        eq("norm 120 -> 120", 120, RateCatalog.normalizeHz(120));
        eq("norm 144 -> 144", 144, RateCatalog.normalizeHz(144));
        eq("norm 165 -> 165", 165, RateCatalog.normalizeHz(165));
        eq("norm 185 -> 185", 185, RateCatalog.normalizeHz(185));

        // Exact ColorOS 17 OplusRefreshRateConfigs rateId enum verification
        eq("rateId 60Hz", 2, RateCatalog.hzToOplusRateId(60));
        eq("rateId 90Hz", 1, RateCatalog.hzToOplusRateId(90));
        eq("rateId 120Hz", 3, RateCatalog.hzToOplusRateId(120));
        eq("rateId 144Hz", 4, RateCatalog.hzToOplusRateId(144));
        eq("rateId 165Hz", 7, RateCatalog.hzToOplusRateId(165));
        eq("rateId 185Hz", 8, RateCatalog.hzToOplusRateId(185));
        eq("rateId 0 -> Auto", 0, RateCatalog.hzToOplusRateId(0));

        // Near-integer inputs map identically
        eq("rateId 119Hz -> 3", 3, RateCatalog.hzToOplusRateId(119));
        eq("rateId 59Hz -> 2", 2, RateCatalog.hzToOplusRateId(59));

        // Labels
        eq("label 0", "Auto (0)", RateCatalog.oplusRateIdLabel(0));
        eq("label 3", "120 Hz (3)", RateCatalog.oplusRateIdLabel(3));
        eq("label 7", "165 Hz (7)", RateCatalog.oplusRateIdLabel(7));

        System.out.println("RateCatalogTest: " + passed + " passed, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
