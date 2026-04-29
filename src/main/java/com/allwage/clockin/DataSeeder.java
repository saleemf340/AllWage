package com.allwage.clockin;

import com.allwage.clockin.model.EmployeeDocument;
import com.allwage.clockin.model.SiteDocument;
import com.allwage.clockin.model.TeamDocument;
import com.allwage.clockin.model.ZoneDocument;
import com.allwage.clockin.model.value.GeoPoint;
import com.allwage.clockin.model.value.OperatingHours;
import com.allwage.clockin.model.value.RuleOverrides;
import com.allwage.clockin.store.DocumentStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Set;

/**
 * Seeds demo data on application startup for testing and demonstration.
 *
 * In a production system, sites, teams, and employees would be managed via
 * dedicated CRUD endpoints. Those controllers were deprioritised in this
 * assessment to focus on the core validation pipeline. The seeded data
 * reflects the example scenario from the PRD.
 *
 * Seeded data:
 *   Site:     Construction Alpha (site-001) — Johannesburg CBD
 *   Team:     Contractors (team-001) — strict mode always on, approval required
 *   Employee: John Smith (emp-001) — on Contractors team, 50m tolerance override
 *   Employee: Jane Doe (emp-002)   — no team, uses site defaults
 */
@Component
public class DataSeeder {

    private static final Logger log = LoggerFactory.getLogger(DataSeeder.class);

    private final DocumentStore store;

    public DataSeeder(DocumentStore store) {
        this.store = store;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void seed() {
        ZonedDateTime now = ZonedDateTime.parse("2025-01-01T08:00:00+02:00");

        // --- Site ---
        SiteDocument site = new SiteDocument(
                "site-001",
                "Construction Alpha",
                new RuleOverrides(30, null, 10, false),
                List.of(
                        new ZoneDocument(
                                "zone-001", "Main Entrance",
                                new GeoPoint(-26.2041, 28.0473),
                                100, true,
                                LocalDate.of(2025, 1, 1), null,
                                new OperatingHours(
                                        Set.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY,
                                               DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY,
                                               DayOfWeek.FRIDAY),
                                        LocalTime.of(6, 0), LocalTime.of(18, 0)
                                )
                        ),
                        new ZoneDocument(
                                "zone-002", "Equipment Yard",
                                new GeoPoint(-26.2051, 28.0483),
                                50, false,
                                LocalDate.of(2025, 1, 1), null,
                                new OperatingHours(
                                        Set.of(DayOfWeek.MONDAY, DayOfWeek.TUESDAY,
                                               DayOfWeek.WEDNESDAY, DayOfWeek.THURSDAY,
                                               DayOfWeek.FRIDAY),
                                        LocalTime.of(7, 0), LocalTime.of(9, 0)
                                )
                        )
                ),
                now, now
        );
        store.save("sites", site.id(), site);

        // --- Team: Contractors — strict mode always, approval required ---
        TeamDocument contractors = new TeamDocument(
                "team-001", "site-001", "Contractors",
                new RuleOverrides(
                        null,
                        new OperatingHours(Set.of(DayOfWeek.values()),
                                LocalTime.of(0, 0), LocalTime.of(23, 59)),
                        10,
                        true
                ),
                now
        );
        store.save("teams", contractors.id(), contractors);

        // --- Employee: John Smith — Contractor with 50m personal tolerance ---
        EmployeeDocument john = new EmployeeDocument(
                "emp-001", "John Smith", "+27821234567",
                List.of(new EmployeeDocument.SiteAssignment(
                        "site-001", "team-001",
                        new RuleOverrides(50, null, null, null)
                )),
                now
        );
        store.save("employees", john.id(), john);

        // --- Employee: Jane Doe — no team, uses site defaults ---
        EmployeeDocument jane = new EmployeeDocument(
                "emp-002", "Jane Doe", "+27829876543",
                List.of(new EmployeeDocument.SiteAssignment(
                        "site-001", null,
                        new RuleOverrides(null, null, null, null)
                )),
                now
        );
        store.save("employees", jane.id(), jane);

        log.info("Demo data seeded — site-001, team-001, emp-001 (John), emp-002 (Jane)");
    }
}
