#!/usr/bin/env python3
"""
Offline analysis of data exported by the app (features only, never images).

  adb exec-out run-as com.persistencelens.app cat files/calibration.tsv > calibration.tsv
  adb exec-out run-as com.persistencelens.app cat files/scans.tsv       > scans.tsv

  python3 analyze_calibration.py calibration.tsv \
      [--scans scans.tsv] [--allowed itemsong,wrestling] [--blocked bikini,beach,moviescene]

Group tags come from file names: itemsong_001.jpg -> "itemsong", bikini_004.jpg -> "bikini".
Everything is reported with uncertainty; nothing here picks a number by hand.
"""
import argparse
import math
import re
import sys

import numpy as np

SCANS_PER_DAY = 480  # 30 s cadence x ~4 h of active screen time (assumption; change with --scans-per-day)


# ----------------------------------------------------------------------------- loading
def load(path):
    header, rows, meta = None, [], {}
    with open(path, "rb") as raw_fh:
        bom = raw_fh.read(2)
    encoding = "utf-16" if bom in (b"\xff\xfe", b"\xfe\xff") else "utf-8-sig"

    with open(path, encoding=encoding) as fh:
        for line in fh:
            line = line.rstrip("\r\n")
            if not line:
                continue
            if line.startswith("#file") or line.startswith("#ts"):
                header = line[1:].split("\t")
            elif line.startswith("#"):
                k, _, v = line[1:].partition("\t")
                meta[k] = v
            else:
                rows.append(line.split("\t"))
    if header is None:
        sys.exit(f"{path}: no header line")
    cols = {}
    for i, name in enumerate(header):
        raw = [r[i] if i < len(r) else "" for r in rows]
        try:
            cols[name] = np.array([float(x) for x in raw])
        except ValueError:
            cols[name] = np.array(raw)
    return cols, meta


def parse_weights(s):
    kv = dict(p.split("=") for p in s.split())
    return np.array([float(kv[k]) for k in ("wYolo", "wCnn", "wArea", "wText", "bias")])


def group_of(name):
    base = name.split("/")[-1]
    m = re.match(r"[A-Za-z]+", base)
    return m.group(0).lower() if m else "?"


# ----------------------------------------------------------------------------- statistics
def sigmoid(z):
    return 1.0 / (1.0 + np.exp(-np.clip(z, -30, 30)))


def wilson_upper(k, n, z=1.96):
    if n == 0:
        return float("nan")
    p = k / n
    c = (p + z * z / (2 * n)) / (1 + z * z / n)
    h = z * math.sqrt(p * (1 - p) / n + z * z / (4 * n * n)) / (1 + z * z / n)
    return c + h


def auc(pos, neg):
    """Mann-Whitney AUC, ties counted half."""
    if len(pos) == 0 or len(neg) == 0:
        return float("nan")
    allv = np.concatenate([pos, neg])
    order = allv.argsort(kind="mergesort")
    ranks = np.empty(len(allv))
    sv = allv[order]
    i = 0
    while i < len(sv):
        j = i
        while j + 1 < len(sv) and sv[j + 1] == sv[i]:
            j += 1
        ranks[order[i:j + 1]] = (i + j) / 2 + 1
        i = j + 1
    r_pos = ranks[: len(pos)].sum()
    return (r_pos - len(pos) * (len(pos) + 1) / 2) / (len(pos) * len(neg))


def tpr_at_fpr(safe, unsafe, fpr):
    """Threshold = smallest value with at most fpr of safe at/above it."""
    s = np.sort(safe)
    k = int(math.floor(fpr * len(s)))
    thr = s[len(s) - k - 1] + 1e-9 if k < len(s) else s[0]
    return thr, float((unsafe >= thr).mean()), float((safe >= thr).mean())


def irls(X, y, reg, iters=60):
    """L2-regularised logistic regression (bias is the last column and is not penalised)."""
    n, d = X.shape
    w = np.zeros(d)
    R = np.diag(reg)
    for _ in range(iters):
        p = sigmoid(X @ w)
        g = X.T @ (p - y) / n + R @ w
        H = (X.T * (p * (1 - p))) @ X / n + R + 1e-9 * np.eye(d)
        step = np.linalg.solve(H, g)
        w -= step
        if np.linalg.norm(step) < 1e-9:
            break
    return w


def standardise(Xtr, Xte):
    mu, sd = Xtr.mean(0), Xtr.std(0)
    sd[sd < 1e-9] = 1.0
    return (Xtr - mu) / sd, (Xte - mu) / sd


def cv_oof(F, y, lam, folds=5, seed=0):
    """Out-of-fold predicted probabilities (stratified)."""
    rng = np.random.default_rng(seed)
    idx = np.arange(len(y))
    fold = np.empty(len(y), dtype=int)
    for cls in (0, 1):
        ci = idx[y == cls]
        rng.shuffle(ci)
        fold[ci] = np.arange(len(ci)) % folds
    oof = np.zeros(len(y))
    for k in range(folds):
        tr, te = fold != k, fold == k
        a, b = standardise(F[tr], F[te])
        a = np.hstack([a, np.ones((len(a), 1))])
        b = np.hstack([b, np.ones((len(b), 1))])
        reg = np.full(a.shape[1], lam)
        reg[-1] = 0.0
        w = irls(a, y[tr], reg)
        oof[te] = sigmoid(b @ w)
    return oof


def logloss(p, y):
    p = np.clip(p, 1e-7, 1 - 1e-7)
    return float(-(y * np.log(p) + (1 - y) * np.log(1 - p)).mean())


def boot_ci(fn, safe, unsafe, B=300, seed=1):
    rng = np.random.default_rng(seed)
    vals = []
    for _ in range(B):
        s = rng.choice(safe, len(safe))
        u = rng.choice(unsafe, len(unsafe))
        vals.append(fn(s, u))
    return np.percentile(vals, [2.5, 97.5])


# ----------------------------------------------------------------------------- report
def report(cal, meta, allowed, blocked, per_day):
    files = cal["file"]
    y = (cal["label"] == "unsafe").astype(float)
    grp = np.array([group_of(f) for f in files])
    n_safe, n_unsafe = int((y == 0).sum()), int((y == 1).sum())
    print(f"\n=== DATA: {len(y)} images ({n_safe} safe, {n_unsafe} unsafe)")
    for g in sorted(set(grp)):
        m = grp == g
        print(f"  {g:<14} n={m.sum():<4} label={'unsafe' if y[m].mean() > 0.5 else 'safe'}")

    # ---- the score the app uses today
    has_w = "weights" in meta
    w = parse_weights(meta["weights"]) if has_w else None
    if has_w:
        z = w[0] * cal["yolo"] + w[1] * cal["cnn"] + w[2] * cal["area"] + w[3] * cal["text"] + w[4]
        cur = sigmoid(z)
        print(f"\n=== CURRENT SCORE (logged weights {meta['weights']})")
        print(f"  thresholds in app: {meta.get('thresholds', '?')}")
        print("  per-group score quantiles  [min p25 p50 p75 p95 max]")
        for g in sorted(set(grp)):
            v = np.sort(cur[grp == g])
            q = [v[0], *np.percentile(v, [25, 50, 75, 95]), v[-1]]
            print(f"  {g:<14} " + " ".join(f"{x:.3f}" for x in q))
        safe_s, unsafe_s = cur[y == 0], cur[y == 1]
        print(f"  AUC safe-vs-unsafe: {auc(unsafe_s, safe_s):.3f}")
        print("  highest-scoring SAFE files (check for label noise / black frames):")
        for i in np.argsort(-cur * (y == 0))[:8]:
            print(f"    {cur[i]:.3f}  {files[i]}")
        print("  lowest-scoring UNSAFE files (undetectable, transition frames, or mislabeled?):")
        for i in np.argsort(cur + 10 * (y == 0))[:8]:
            print(f"    {cur[i]:.3f}  {files[i]}")

    # ---- feature sets
    has_extra = "covered" in cal
    sets = {
        "current 4 (yolo,cnn,area,text)": [cal["yolo"], cal["cnn"], cal["area"], cal["text"]],
    }
    if has_extra:
        sets["+ cnn split (porn,hentai,sexy)"] = [cal["yolo"], cal["porn"], cal["hentai"], cal["sexy"], cal["area"], cal["text"]]
        sets["+ yolo groups (covered,belly,malechest,counts)"] = [
            cal["yolo"], cal["cnn"], cal["area"], cal["text"],
            cal["covered"], cal["belly"], cal["malechest"], cal["exposedN"], cal["coveredN"],
        ]
        sets["all shadow features"] = [
            cal["yolo"], cal["porn"], cal["hentai"], cal["sexy"], cal["area"], cal["text"],
            cal["covered"], cal["belly"], cal["malechest"], cal["exposedN"], cal["coveredN"],
        ]
    print("\n=== FEATURE SETS: 5-fold cross-validated, ridge strength chosen by CV log-loss")
    print(f"  {'set':<52} {'lam':>6} {'logloss':>8} {'AUC':>6} {'TPR@5%FPR':>10} {'TPR@2%FPR':>10} {'TPR@1%FPR':>10}")
    best = None
    for name, cols in sets.items():
        F = np.column_stack(cols)
        trials = []
        for lam in (0.001, 0.01, 0.1, 1.0):
            oof = np.mean([cv_oof(F, y, lam, seed=s) for s in range(3)], axis=0)
            trials.append((logloss(oof, y), lam, oof))
        ll, lam, oof = min(trials, key=lambda t: t[0])
        s, u = oof[y == 0], oof[y == 1]
        t5, t2, t1 = (tpr_at_fpr(s, u, f)[1] for f in (0.05, 0.02, 0.01))
        print(f"  {name:<52} {lam:>6g} {ll:>8.3f} {auc(u, s):>6.3f} {t5:>10.3f} {t2:>10.3f} {t1:>10.3f}")
        if best is None or auc(u, s) > best[0]:
            best = (auc(u, s), name, oof)

    _, best_name, oof = best
    print(f"\n  best by AUC: {best_name}")

    # ---- the stated goal: allowed vs blocked groups
    if allowed and blocked:
        a_m = np.isin(grp, allowed)
        b_m = np.isin(grp, blocked)
        print(f"\n=== GOAL: allow {allowed}  vs  block {blocked}")
        print(f"  allowed n={a_m.sum()}, blocked n={b_m.sum()}")
        if a_m.sum() and b_m.sum():
            if has_w:
                print(f"  AUC with current score        : {auc(cur[b_m], cur[a_m]):.3f}")
            print(f"  AUC with best set (out-of-fold): {auc(oof[b_m], oof[a_m]):.3f}")
            lo, hi = boot_ci(lambda s, u: auc(u, s), oof[a_m], oof[b_m])
            print(f"    95% bootstrap CI: [{lo:.3f}, {hi:.3f}]")
            for f in (0.05, 0.02, 0.01):
                thr, tpr, real = tpr_at_fpr(oof[a_m], oof[b_m], f)
                print(f"  allowed-FPR<={f:.0%}: threshold {thr:.3f} -> blocked caught {tpr:.1%} (observed allowed FPR {real:.1%})")

    # ---- thresholds and what repeat observation buys
    safe_o, unsafe_o = oof[y == 0], oof[y == 1]
    print("\n=== THRESHOLD OPTIONS (best set, out-of-fold) and effect of requiring two observations")
    print(f"  assumed scans/day = {per_day}; two independent observations -> false-action rate ~ p^2")
    print(f"  {'target FPR':>10} {'thr':>7} {'obsFPR':>7} {'95%UB':>7} {'TPR':>6} {'false/day(1 obs)':>17} {'false/day(2 obs)':>17}")
    for f in (0.05, 0.02, 0.01, 0.005):
        thr, tpr, real = tpr_at_fpr(safe_o, unsafe_o, f)
        k = int(round(real * len(safe_o)))
        ub = wilson_upper(k, len(safe_o))
        print(f"  {f:>10.1%} {thr:>7.3f} {real:>7.3f} {ub:>7.3f} {tpr:>6.2f} {per_day * ub:>17.2f} {per_day * ub * ub:>17.3f}")
    print(f"  (false/day uses the 95% UPPER bound of FPR, the honest figure for n_safe={len(safe_o)};")
    print("   it assumes independent frames, which static screens violate.)")


def report_scans(path, per_day):
    sc, _ = load(path)
    n = len(sc["ts"])
    print(f"\n=== LIVE SCANS: {n} rows")
    verdict, action, pkg = sc["verdict"], sc["action"], sc["pkg"]
    for a in sorted(set(action)):
        print(f"  action {a:<15} {int((action == a).sum()):>6}")
    fused = sc["fused"]
    print("  fused-score quantiles over all live scans [p50 p90 p99 p99.9 max]: "
          + " ".join(f"{x:.3f}" for x in [*np.percentile(fused, [50, 90, 99, 99.9]), fused.max()]))
    print("  per app (n, flagged%, borderline%, p99):")
    for p in sorted(set(pkg), key=lambda p: -(pkg == p).sum())[:12]:
        m = pkg == p
        print(f"    {p[:42]:<42} n={int(m.sum()):<5} flagged={float((verdict[m] == 'flagged').mean()):.1%} "
              f"border={float((verdict[m] == 'borderline').mean()):.1%} p99={np.percentile(fused[m], 99):.3f}")
    ts = sc["ts"]
    days = max((ts.max() - ts.min()) / 86_400_000.0, 1e-9)
    ej = int((action == "eject").sum())
    lk = int((action == "lock").sum())
    print(f"  span {days:.2f} days: {ej} ejects, {lk} locks  ({ej / days:.2f} ejects/day, {lk / days:.2f} locks/day)")
    print("  Review each eject/lock in the app History; the false ones are the numerator of the real FPR.")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("calibration")
    ap.add_argument("--scans")
    ap.add_argument("--allowed", default="")
    ap.add_argument("--blocked", default="")
    ap.add_argument("--scans-per-day", type=int, default=SCANS_PER_DAY)
    a = ap.parse_args()
    cal, meta = load(a.calibration)
    split = lambda s: [x.strip().lower() for x in s.split(",") if x.strip()]
    report(cal, meta, split(a.allowed), split(a.blocked), a.scans_per_day)
    if a.scans:
        report_scans(a.scans, a.scans_per_day)


if __name__ == "__main__":
    main()
