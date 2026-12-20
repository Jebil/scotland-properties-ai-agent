package com.scotland.propertyagent.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.List;
import java.util.Locale;

public record SearchFilterRequest(
    String centerLocation,
    @JsonSetter(nulls = Nulls.AS_EMPTY) @DecimalMin("0.5") @DecimalMax("50.0") double radiusMiles,
    List<String> propertyTypes,
    List<String> transportModes,
    @JsonSetter(nulls = Nulls.AS_EMPTY) @Min(0) @Max(60) int minServicesPerHour,
    @JsonSetter(nulls = Nulls.AS_EMPTY) @Min(0) @Max(10_000_000) int maxPrice,
    @JsonSetter(nulls = Nulls.AS_EMPTY) @Min(0) @Max(15) int minBedrooms,
    @JsonSetter(nulls = Nulls.AS_EMPTY) @Min(5) @Max(240) int maxDoorToCentralCommuteMins,
    @JsonSetter(nulls = Nulls.AS_EMPTY) boolean requireFreeStationParking,
    @JsonSetter(nulls = Nulls.AS_EMPTY) boolean requireStepFreeCategoryA,
    @Size(max = 25, message = "At most 25 dynamic criteria are allowed") List<@Valid CriterionWeight> dynamicCriteria,
    String portalProvider,
    Boolean bypassHardFilters,
    // FEAT-04: Dual-Commuter Household Mode (Partner B)
    String secondCenterLocation,
    @Min(5) @Max(240) Integer maxSecondCommuteMins,
    List<String> secondTransportModes,
    // FEAT-01: Scottish Offers Over, Home Report LTV & LBTT Upfront Cash Model
    @Min(-20) @Max(50) Integer offersOverPremiumPct,
    @Min(0) @Max(100) Integer depositPct,
    Boolean firstTimeBuyer,
    Boolean additionalDwelling,
    @Min(0) @Max(10_000_000) Integer maxUpfrontCashGbp,
    // FEAT-05: Buyer Workflow Tab Filter ("ALL", "SHORTLISTED", "HIDDEN")
    String workflowFilter,
    // Quiet Life & Country mode ("COMMUTER" or "RURAL_QUIET")
    String searchMode,
    @DecimalMin("0.0") @DecimalMax("500.0") Double minPlotAcres,
    Boolean requireSubstantialLand,
    Boolean requireGated
) {
    public static final String WHOLE_SCOTLAND_LABEL = "Whole Scotland";

    public static boolean isWholeScotlandLabel(String location) {
        if (location == null) {
            return false;
        }
        String norm = location.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        return norm.equals("whole scotland")
            || norm.equals("all scotland")
            || norm.equals("all of scotland")
            || norm.equals("scotland")
            || norm.equals("scotland-wide")
            || norm.equals("scotland wide");
    }

    public static boolean isWholeScotlandScope(String centerLocation, String searchMode) {
        if (isWholeScotlandLabel(centerLocation)) {
            return true;
        }
        return "RURAL_QUIET".equalsIgnoreCase(searchMode)
            && (centerLocation == null || centerLocation.isBlank());
    }

    public boolean isWholeScotland() {
        return isWholeScotlandScope(centerLocation, searchMode);
    }

    @JsonCreator(mode = JsonCreator.Mode.PROPERTIES)
    public SearchFilterRequest {
        if (portalProvider == null || portalProvider.isBlank()) {
            portalProvider = "rightmove";
        }
        if (bypassHardFilters == null) {
            bypassHardFilters = false;
        }
        if (radiusMiles == 0.0) {
            radiusMiles = 15.0;
        }
        if (maxDoorToCentralCommuteMins == 0) {
            maxDoorToCentralCommuteMins = 45;
        }
        if (maxSecondCommuteMins == null || maxSecondCommuteMins == 0) {
            maxSecondCommuteMins = 45;
        }
        if (depositPct == null) {
            depositPct = 15;
        }
        if (firstTimeBuyer == null) {
            firstTimeBuyer = false;
        }
        if (additionalDwelling == null) {
            additionalDwelling = false;
        }
        if (maxUpfrontCashGbp == null) {
            maxUpfrontCashGbp = 0;
        }
        if (workflowFilter == null || workflowFilter.isBlank()) {
            workflowFilter = "ALL";
        }
        if (searchMode == null || searchMode.isBlank()) {
            searchMode = "COMMUTER";
        } else {
            String upper = searchMode.trim().toUpperCase(Locale.ROOT);
            searchMode = "RURAL_QUIET".equals(upper) ? "RURAL_QUIET" : "COMMUTER";
        }
        if (minPlotAcres == null || !Double.isFinite(minPlotAcres) || minPlotAcres < 0.0) {
            minPlotAcres = 0.0;
        }
        if (requireSubstantialLand == null) {
            requireSubstantialLand = false;
        }
        if (requireGated == null) {
            requireGated = false;
        }
    }

    /**
     * Backward-compatible 22-arg constructor for Phase 3 callers & tests.
     */
    public SearchFilterRequest(
        String centerLocation,
        double radiusMiles,
        List<String> propertyTypes,
        List<String> transportModes,
        int minServicesPerHour,
        int maxPrice,
        int minBedrooms,
        int maxDoorToCentralCommuteMins,
        boolean requireFreeStationParking,
        boolean requireStepFreeCategoryA,
        List<CriterionWeight> dynamicCriteria,
        String portalProvider,
        Boolean bypassHardFilters,
        String secondCenterLocation,
        Integer maxSecondCommuteMins,
        List<String> secondTransportModes,
        Integer offersOverPremiumPct,
        Integer depositPct,
        Boolean firstTimeBuyer,
        Boolean additionalDwelling,
        Integer maxUpfrontCashGbp,
        String workflowFilter
    ) {
        this(
            centerLocation, radiusMiles, propertyTypes, transportModes, minServicesPerHour,
            maxPrice, minBedrooms, maxDoorToCentralCommuteMins, requireFreeStationParking,
            requireStepFreeCategoryA, dynamicCriteria, portalProvider, bypassHardFilters,
            secondCenterLocation, maxSecondCommuteMins, secondTransportModes,
            offersOverPremiumPct, depositPct, firstTimeBuyer, additionalDwelling,
            maxUpfrontCashGbp, workflowFilter, "COMMUTER", 0.0, false, false
        );
    }

    /**
     * Backward-compatible 13-arg constructor for Phase 1 / Phase 2 / Phase 2.5 callers & tests.
     */
    public SearchFilterRequest(
        String centerLocation,
        double radiusMiles,
        List<String> propertyTypes,
        List<String> transportModes,
        int minServicesPerHour,
        int maxPrice,
        int minBedrooms,
        int maxDoorToCentralCommuteMins,
        boolean requireFreeStationParking,
        boolean requireStepFreeCategoryA,
        List<CriterionWeight> dynamicCriteria,
        String portalProvider,
        Boolean bypassHardFilters
    ) {
        this(
            centerLocation,
            radiusMiles,
            propertyTypes,
            transportModes,
            minServicesPerHour,
            maxPrice,
            minBedrooms,
            maxDoorToCentralCommuteMins,
            requireFreeStationParking,
            requireStepFreeCategoryA,
            dynamicCriteria,
            portalProvider,
            bypassHardFilters,
            null,
            45,
            null,
            null,
            15,
            false,
            false,
            0,
            "ALL",
            "COMMUTER",
            0.0,
            false,
            false
        );
    }

    public record CriterionWeight(
        @NotBlank String rule,
        String priority // MUST_HAVE, HIGH, MEDIUM, NICE_TO_HAVE
    ) {}
}
