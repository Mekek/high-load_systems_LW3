package ifmo.poster.order.client;

import ifmo.poster.contracts.user.UserDto;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

@FeignClient(
        name = "${clients.user-service.service-id}",
        url = "${clients.user-service.url:}",
        path = "/internal/users"
)
public interface UserClient {

    @GetMapping("/{id}")
    UserDto getById(@PathVariable("id") Long id);
}
