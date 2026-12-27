package com.encircle360.oss.bankbote.qonto;

import com.encircle360.oss.bankbote.source.SourceDetails.Balance;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * Compares the balances Qonto gives along the completed transactions of a window: in the order of
 * {@code settled_at}, the balance after each transaction must be the balance after the one before
 * plus its amount. A break means that a completed transaction is missing from the list or was
 * changed, for example one that Qonto reversed after it was completed.
 *
 * <p>The first transaction of the window has none before it and is the start of the chain, not a
 * comparison. Transactions settled at the same instant have no order among themselves; they are
 * compared as a group, which holds when the balances before and after its transactions can form one
 * chain from the balance before the group. A group is never a break only because of the order in
 * which Qonto listed it. After a break, the chain starts again at the next single transaction.
 */
final class QontoBalanceChain {

  private QontoBalanceChain() {}

  /**
   * Whether the balances of the transactions form a chain: {@code MATCHES} when every comparison
   * held, {@code DIFFERS} when one did not, and {@code NOT_CHECKED} when a transaction carries no
   * balance or there was nothing to compare.
   */
  static Balance check(List<QontoTransaction> transactions) {
    if (transactions.stream().anyMatch(transaction -> transaction.settledBalance() == null)) {
      return Balance.NOT_CHECKED;
    }
    Map<Instant, List<QontoTransaction>> groups =
        transactions.stream()
            .collect(
                Collectors.groupingBy(
                    QontoTransaction::settledAt, TreeMap::new, Collectors.toList()));
    BigDecimal balance = null;
    boolean compared = false;
    boolean broken = false;
    for (List<QontoTransaction> group : groups.values()) {
      BigDecimal single = group.size() == 1 ? group.getFirst().settledBalance() : null;
      if (balance == null && single != null) {
        balance = single;
        continue;
      }
      // Every balance a transaction of the group leaves counts one up, every balance one starts
      // from counts one down, and so does nothing for the balance before the group, which counts
      // one up. In a chain all cancel out except its end.
      Map<BigDecimal, Integer> open = new HashMap<>();
      if (balance != null) {
        open.merge(balance, 1, Integer::sum);
      }
      for (QontoTransaction transaction : group) {
        open.merge(transaction.settledBalance().subtract(transaction.amount()), -1, Integer::sum);
        open.merge(transaction.settledBalance(), 1, Integer::sum);
      }
      List<BigDecimal> ends =
          open.entrySet().stream()
              .filter(entry -> entry.getValue() > 0)
              .flatMap(entry -> Collections.nCopies(entry.getValue(), entry.getKey()).stream())
              .toList();
      compared = true;
      broken |= ends.size() > 1;
      balance = ends.size() == 1 ? ends.getFirst() : single;
    }
    if (broken) {
      return Balance.DIFFERS;
    }
    return compared ? Balance.MATCHES : Balance.NOT_CHECKED;
  }
}
