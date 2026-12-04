package pe.edu.upc.predictivemaintain.subscription.support;

import pe.edu.upc.predictivemaintain.shared.domain.model.valueobjects.PageQuery;
import pe.edu.upc.predictivemaintain.shared.domain.model.valueobjects.PagedResult;
import pe.edu.upc.predictivemaintain.subscription.domain.model.aggregates.Invoice;
import pe.edu.upc.predictivemaintain.subscription.domain.repositories.InvoiceRepository;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

public class InMemoryInvoiceRepository implements InvoiceRepository {

    public final List<Invoice> invoices = new ArrayList<>();

    @Override
    public Invoice save(Invoice invoice) {
        invoices.add(invoice);
        return invoice;
    }

    @Override
    public PagedResult<Invoice> findByTenantId(UUID tenantId, PageQuery page) {
        List<Invoice> mine = invoices.stream()
                .filter(invoice -> invoice.getTenantId().equals(tenantId))
                .sorted(Comparator.comparing(Invoice::getIssuedAt).reversed())
                .toList();
        int from = Math.min(page.page() * page.size(), mine.size());
        int to = Math.min(from + page.size(), mine.size());
        return new PagedResult<>(mine.subList(from, to), mine.size(), page.page(), page.size());
    }
}
