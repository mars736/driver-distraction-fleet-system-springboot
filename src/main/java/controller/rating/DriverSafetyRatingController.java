package controller.rating;

import common.exception.BusinessException;
import common.response.Result;
import common.security.UserContext;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import service.rating.DriverSafetyRating.MySafetyRatingView;
import service.rating.DriverSafetyRating.SafetyRatingBatchView;
import service.rating.DriverSafetyRatingStore;
import service.rating.HdfsDriverRatings;

import java.util.UUID;

@RestController
@RequestMapping("/api/operations/driver-safety-rating")
@RequiredArgsConstructor
public class DriverSafetyRatingController {
    private final DriverSafetyRatingStore ratings;
    private final HdfsDriverRatings publishedRatings;

    @PostMapping("/batches")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Result<SafetyRatingBatchView> start() {
        return Result.success(ratings.manual().view());
    }

    @GetMapping("/batches/{id}")
    public Result<SafetyRatingBatchView> get(@PathVariable UUID id) {
        return Result.success(ratings.get(id.toString()).view());
    }

    @GetMapping("/me")
    public Result<MySafetyRatingView> me() {
        return Result.success(publishedRatings.mine(UserContext.get().userId()));
    }

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<Result<Void>> failure(BusinessException ex) {
        return ResponseEntity.status(ex.getCode()).body(Result.error(ex.getCode(), ex.getMessage()));
    }
}
