package com.bus.booking.controller;

import com.bus.booking.dto.request.ScheduleMaintenanceRequest;
import com.bus.booking.dto.response.BusDto;
import com.bus.booking.dto.response.MaintenanceDto;
import com.bus.booking.dto.response.PartnerDto;
import com.bus.booking.security.CustomUserDetails;
import com.bus.booking.service.MaintenanceService;
import com.bus.booking.service.OperatorService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Controller Web MVC cho Phân hệ Quản lý & Bảo trì Đội xe của Nhà xe (Operator / Admin)
 * - ADMIN: Xem được danh sách tất cả các hãng xe (FUTA, Hoàng Long...) và lọc theo từng hãng.
 * - OPERATOR (Phương Trang / Hoàng Long): Chỉ xem và thao tác bảo trì trên các xe thuộc hãng của mình.
 */
@Slf4j
@Controller
@RequestMapping("/operator")
@RequiredArgsConstructor
public class WebOperatorController {

    private final OperatorService operatorService;
    private final MaintenanceService maintenanceService;

    @GetMapping({"", "/maintenance"})
    public String showMaintenancePortal(
            @RequestParam(value = "operatorId", required = false) Long selectedOperatorId,
            Model model,
            RedirectAttributes redirectAttributes) {

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (!isStaff(auth)) {
            redirectAttributes.addFlashAttribute("errorMessage",
                    "Yêu cầu quyền Điều hành Nhà xe hoặc Quản trị viên để truy cập trang Bảo trì đội xe.");
            return "redirect:/login";
        }

        boolean isAdmin = hasRole(auth, "ROLE_ADMIN");
        CustomUserDetails user = (auth.getPrincipal() instanceof CustomUserDetails u) ? u : null;

        // 1. Lấy danh sách hãng xe theo phân quyền (Admin: tất cả; Operator: duy nhất hãng mình)
        List<PartnerDto> partners = operatorService.getPartnersForCurrentScope();

        // 2. Lấy danh sách xe (Admin: tất cả hoặc lọc theo selectedOperatorId; Operator: chỉ xe của hãng mình)
        Long filterOpId = isAdmin ? selectedOperatorId : null;
        List<BusDto> buses = operatorService.getBuses(filterOpId);

        // 3. Gom lịch sử/lịch bảo trì của các xe đang hiển thị
        List<MaintenanceDto> maintenanceLogs = new ArrayList<>();
        for (BusDto bus : buses) {
            maintenanceLogs.addAll(operatorService.getMaintenanceLogsByBus(bus.getId()));
        }
        maintenanceLogs.sort(Comparator.comparing(MaintenanceDto::getStartTime, Comparator.nullsLast(Comparator.reverseOrder())));

        model.addAttribute("isAdmin", isAdmin);
        model.addAttribute("currentUsername", user != null ? user.getUsername() : auth.getName());
        model.addAttribute("currentFullName", user != null ? user.getFullName() : auth.getName());
        model.addAttribute("currentOperatorName", user != null && user.getOperatorName() != null
                ? user.getOperatorName()
                : "Toàn Hệ Thống (Admin)");
        model.addAttribute("partners", partners);
        model.addAttribute("selectedOperatorId", filterOpId);
        model.addAttribute("buses", buses);
        model.addAttribute("maintenanceLogs", maintenanceLogs);

        return "operator/maintenance";
    }

    /**
     * Bật / tắt nhanh trạng thái xe: ACTIVE <-> MAINTENANCE (PRG Pattern)
     */
    @PostMapping("/maintenance/buses/{id}/status")
    public String toggleBusStatus(
            @PathVariable("id") Long busId,
            @RequestParam("status") String status,
            @RequestParam(value = "operatorId", required = false) Long selectedOperatorId,
            RedirectAttributes redirectAttributes) {

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (!isStaff(auth)) {
            redirectAttributes.addFlashAttribute("errorMessage", "Bạn không có quyền thực hiện thao tác này!");
            return "redirect:/login";
        }

        if (!canManageBus(auth, busId)) {
            log.warn("[SECURITY-BLOCKED] User {} cố gắng đổi trạng thái xe ID={} không thuộc hãng của mình",
                    auth.getName(), busId);
            redirectAttributes.addFlashAttribute("errorMessage",
                    "Từ chối thao tác: Bạn chỉ được phép bảo trì xe thuộc hãng xe của mình!");
            return buildRedirectUrl(selectedOperatorId);
        }

        try {
            BusDto updated = operatorService.updateBusStatus(busId, status);
            redirectAttributes.addFlashAttribute("successMessage",
                    String.format("Đã chuyển trạng thái xe %s (%s) sang %s.",
                            updated.getPlateNumber(), updated.getOperatorCode(), updated.getStatus().name()));
        } catch (Exception ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }

        return buildRedirectUrl(selectedOperatorId);
    }

    /**
     * Lên lịch bảo trì định kỳ có kiểm tra khoảng đệm an toàn 48h (PRG Pattern)
     */
    @PostMapping("/maintenance/schedule")
    public String scheduleMaintenance(
            @RequestParam("busId") Long busId,
            @RequestParam("startTime") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime startTime,
            @RequestParam("endTime") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime endTime,
            @RequestParam(value = "maintenanceType", defaultValue = "PERIODIC") String maintenanceType,
            @RequestParam(value = "cost", required = false) BigDecimal cost,
            @RequestParam(value = "description", required = false) String description,
            @RequestParam(value = "operatorId", required = false) Long selectedOperatorId,
            RedirectAttributes redirectAttributes) {

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (!isStaff(auth)) {
            redirectAttributes.addFlashAttribute("errorMessage", "Bạn không có quyền thực hiện thao tác này!");
            return "redirect:/login";
        }

        if (!canManageBus(auth, busId)) {
            log.warn("[SECURITY-BLOCKED] User {} cố gắng lên lịch bảo trì xe ID={} không thuộc hãng của mình",
                    auth.getName(), busId);
            redirectAttributes.addFlashAttribute("errorMessage",
                    "Từ chối thao tác: Bạn chỉ được phép lên lịch bảo trì cho xe thuộc hãng của mình!");
            return buildRedirectUrl(selectedOperatorId);
        }

        try {
            ScheduleMaintenanceRequest req = ScheduleMaintenanceRequest.builder()
                    .busId(busId)
                    .startTime(startTime)
                    .endTime(endTime)
                    .maintenanceType(maintenanceType)
                    .cost(cost != null ? cost : BigDecimal.ZERO)
                    .description(description)
                    .build();
            var res = maintenanceService.scheduleMaintenance(req);
            redirectAttributes.addFlashAttribute("successMessage",
                    "Lên lịch bảo trì thành công cho xe " + res.getPlateNumber() + "!");
        } catch (Exception ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }

        return buildRedirectUrl(selectedOperatorId);
    }

    private boolean isStaff(Authentication auth) {
        return auth != null && auth.isAuthenticated() && (hasRole(auth, "ROLE_ADMIN") || hasRole(auth, "ROLE_OPERATOR"));
    }

    private boolean hasRole(Authentication auth, String role) {
        return auth.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals(role));
    }

    /**
     * Bảo đảm Operator chỉ thao tác được trên xe của chính hãng mình; Admin có toàn quyền.
     */
    private boolean canManageBus(Authentication auth, Long busId) {
        if (hasRole(auth, "ROLE_ADMIN")) {
            return true;
        }
        return operatorService.getBuses(null).stream().anyMatch(b -> b.getId().equals(busId));
    }

    private String buildRedirectUrl(Long operatorId) {
        return operatorId != null
                ? "redirect:/operator/maintenance?operatorId=" + operatorId
                : "redirect:/operator/maintenance";
    }
}
