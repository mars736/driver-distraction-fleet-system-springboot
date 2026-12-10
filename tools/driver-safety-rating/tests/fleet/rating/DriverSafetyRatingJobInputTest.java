package fleet.rating;

import org.apache.hadoop.io.Text;

/** The first job reads a blank manifest placeholder when the batch has no alert files. */
public final class DriverSafetyRatingJobInputTest {
    public static void main(String[] args) throws Exception {
        new DriverSafetyRatingJob.AlertMapper().map(null, new Text(), null);
        System.out.println("Empty alert manifest is accepted.");
    }
}
