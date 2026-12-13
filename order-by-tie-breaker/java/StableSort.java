import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

public final class StableSort {

    // Nối id vào cuối Sort, cùng chiều với cột sort cuối cùng
    public static Pageable withId(Pageable pageable) {
        Sort sort = pageable.getSort();
        if (pageable.isUnpaged() || sort.getOrderFor("id") != null) {
            return pageable;
        }
        Sort.Direction direction = sort.stream()
                .reduce((first, second) -> second)
                .map(Sort.Order::getDirection)
                .orElse(Sort.Direction.DESC);
        return PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(),
                sort.and(Sort.by(direction, "id")));
    }
}
