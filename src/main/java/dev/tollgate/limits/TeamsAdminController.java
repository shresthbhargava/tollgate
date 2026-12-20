package dev.tollgate.limits;

import dev.tollgate.web.AdminAuth;
import dev.tollgate.web.ApiException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;

@RestController
@RequestMapping("/admin/teams")
class TeamsAdminController {

    record BudgetRequest(BigDecimal monthlyUsd) {
    }

    private final SpendControl spend;
    private final AdminAuth admin;

    TeamsAdminController(SpendControl spend, AdminAuth admin) {
        this.spend = spend;
        this.admin = admin;
    }

    @GetMapping
    List<SpendControl.ListedTeam> list(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        admin.require(authorization);
        return spend.teams();
    }

    @PutMapping("/{team}/budget")
    SpendControl.TeamUsage setBudget(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @PathVariable String team, @RequestBody BudgetRequest request) {
        admin.require(authorization);
        if (request.monthlyUsd() == null || request.monthlyUsd().signum() < 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "invalid_request_error",
                    "'monthlyUsd' must be zero or more");
        }
        spend.setBudget(team, request.monthlyUsd());
        return spend.usage(team);
    }

    @GetMapping("/{team}/usage")
    SpendControl.TeamUsage usage(
            @RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @PathVariable String team) {
        admin.require(authorization);
        return spend.usage(team);
    }
}
