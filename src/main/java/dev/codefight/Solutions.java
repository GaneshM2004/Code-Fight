package dev.codefight;

import java.util.*;
import java.util.function.LongPredicate;

/** Trusted reference answers for the array catalog. Never mutate the input sent to the judge. */
final class Solutions {
    private Solutions() {}

    static long solve(ProblemBank.Generator g, int[] a, int k) {
        int n = a.length;
        return switch (g) {
            case WINDOW -> Arrays.stream(windows(a,k)).max().orElseThrow();
            case ABOVE -> Arrays.stream(a).filter(x -> x > k).count();
            case STREAK -> {
                int run = 0, best = 0;
                for (int x : a) {
                    run = x == k ? run+1 : 0;
                    best = Math.max(best,run);
                }
                yield best;
            }
            case TOP -> {
                int[] sorted = sorted(a);
                yield Arrays.stream(sorted,n-k,n).asLongStream().sum();
            }
            case REPEAT -> {
                var seen = new HashSet<Integer>();
                int i = 0;
                while (i < n && seen.add(a[i])) i++;
                yield i == n ? -1 : i;
            }
            case GAP -> {
                long gap = 0;
                for (int i=1;i<n;i++) gap = Math.max(gap,Math.abs((long)a[i]-a[i-1]));
                yield gap;
            }
            case DISTINCT -> Arrays.stream(a).distinct().count();
            case PARITY -> {
                int changes = 0;
                for (int i=0;i<n;i++) if ((a[i]&1) != (i&1)) changes++;
                yield Math.min(changes,n-changes);
            }
            case BALANCE -> {
                long right = Arrays.stream(a).asLongStream().sum(), left = 0;
                int answer = -1;
                for (int i=0;i<n;i++) {
                    right -= a[i];
                    if (left == right) { answer=i; break; }
                    left += a[i];
                }
                yield answer;
            }
            case PEAKS -> {
                int peaks = 0;
                for (int i=1;i<n-1;i++) if (a[i]>a[i-1] && a[i]>a[i+1]) peaks++;
                yield peaks;
            }
            case PAIRS -> {
                var counts = new HashMap<Integer,Integer>();
                long pairs = 0;
                for (int x : a) {
                    pairs += counts.getOrDefault(k-x,0);
                    counts.merge(x,1,Integer::sum);
                }
                yield pairs;
            }
            case TARGET -> {
                var freq = new HashMap<Long,Integer>();
                freq.put(0L,1);
                long sum = 0, hits = 0;
                for (int x : a) {
                    sum += x;
                    hits += freq.getOrDefault(sum-k,0);
                    freq.merge(sum,1,Integer::sum);
                }
                yield hits;
            }
            case LIMITED -> atMost(a,k,true);
            case PARTITION -> firstTrue(Arrays.stream(a).max().orElseThrow(),
                    Arrays.stream(a).asLongStream().sum(), cap -> {
                int blocks = 1;
                long sum = 0;
                for (int x : a) {
                    if (sum+x > cap) { blocks++; sum=0; }
                    sum += x;
                }
                return blocks <= k;
            });
            case NEXT -> {
                int[] stack = new int[n];
                int size = 0;
                long sum = 0;
                for (int i=0;i<n;i++) {
                    while (size>0 && a[stack[size-1]] < a[i]) sum += i-stack[--size];
                    stack[size++] = i;
                }
                yield sum;
            }
            case INVERSIONS -> {
                int[] order = sorted(a);
                var counts = new Fenwick(n);
                long inversions = 0;
                for (int i=n-1;i>=0;i--) {
                    int rank = Arrays.binarySearch(order,a[i])+1;
                    inversions += counts.sum(rank-1);
                    counts.add(rank,1);
                }
                yield inversions;
            }
            case LIS -> {
                int[] tails = new int[n];
                int size = 0;
                for (int x : a) {
                    int pos = Arrays.binarySearch(tails,0,size,x);
                    if (pos < 0) pos = -pos-1;
                    tails[pos] = x;
                    if (pos == size) size++;
                }
                yield size;
            }
            case DISTANCE -> {
                var freq = new HashMap<Integer,Integer>();
                for (int x : a) freq.merge(x,1,Integer::sum);
                yield freq.keySet().stream().filter(x -> k==0 ? freq.get(x)>1 : freq.containsKey(x+k)).count();
            }
            case GROUP -> {
                int[] flags = Arrays.stream(a).map(x -> x<=k ? 1 : 0).toArray();
                int count = Arrays.stream(flags).sum();
                yield count==0 ? 0 : count-Arrays.stream(windows(flags,count)).max().orElseThrow();
            }
            case TWINS -> {
                long[] sums = windows(a,k);
                long left = sums[0], best = Long.MIN_VALUE;
                for (int i=k;i<sums.length;i++) {
                    left = Math.max(left,sums[i-k]);
                    best = Math.max(best,left+sums[i]);
                }
                yield best;
            }
            case SHORTEST -> shortest(a,k);
            case EXACT -> atMost(a,k,false)-atMost(a,k-1,false);
            case MAXIMA -> {
                var q = new ArrayDeque<Integer>();
                long total = 0;
                for (int i=0;i<n;i++) {
                    while (!q.isEmpty() && q.getFirst()<=i-k) q.removeFirst();
                    while (!q.isEmpty() && a[q.getLast()]<=a[i]) q.removeLast();
                    q.addLast(i);
                    if (i>=k-1) total += a[q.getFirst()];
                }
                yield total;
            }
            case SPACING -> {
                int[] x = sorted(a);
                // The first infeasible spacing is one greater than the optimum.
                yield firstTrue(1,(long)x[n-1]-x[0]+1,d -> {
                    int used = 1, last = x[0];
                    for (int i=1;i<n;i++) if ((long)x[i]-last>=d) { used++; last=x[i]; }
                    return used < k;
                })-1;
            }
            case MEDIAN -> {
                // Lower median >= k iff strictly more than half the entries are >= k.
                var counts = new Fenwick(2*n+1);
                int balance = n+1;
                counts.add(balance,1);
                long total = 0;
                for (int x : a) {
                    balance += x>=k ? 1 : -1;
                    total += counts.sum(balance-1);
                    counts.add(balance,1);
                }
                yield total;
            }
            case MINIMA -> {
                int[] stack = new int[n];
                int size = 0;
                long sum = 0;
                for (int i=0;i<=n;i++) {
                    while (size>0 && (i==n || a[stack[size-1]]>=a[i])) {
                        int mid = stack[--size], left = size==0 ? -1 : stack[size-1];
                        sum += (long)a[mid]*(mid-left)*(i-mid);
                    }
                    if (i<n) stack[size++]=i;
                }
                yield sum;
            }
            case KTH -> {
                int[] x = sorted(a);
                yield firstTrue(0,(long)x[n-1]-x[0],d -> {
                    long pairs = 0;
                    for (int l=0,r=0;r<n;r++) {
                        while ((long)x[r]-x[l]>d) l++;
                        pairs += r-l;
                    }
                    return pairs >= k;
                });
            }
            case SEGMENTS -> segments(a,k);
            case INCREASING -> increasing(a,k);
            case MERGE -> merge(a);
        };
    }

    private static int[] sorted(int[] a) {
        int[] copy = a.clone();
        Arrays.sort(copy);
        return copy;
    }

    private static long[] windows(int[] a, int k) {
        long[] sums = new long[a.length-k+1];
        long sum = 0;
        for (int i=0;i<a.length;i++) {
            sum += a[i];
            if (i>=k) sum -= a[i-k];
            if (i>=k-1) sums[i-k+1]=sum;
        }
        return sums;
    }

    private static long atMost(int[] a, int k, boolean longest) {
        var freq = new HashMap<Integer,Integer>();
        long answer = 0;
        for (int l=0,r=0;r<a.length;r++) {
            freq.merge(a[r],1,Integer::sum);
            while (freq.size()>k) {
                int x = a[l++];
                if (freq.merge(x,-1,Integer::sum)==0) freq.remove(x);
            }
            answer = longest ? Math.max(answer,r-l+1) : answer+r-l+1;
        }
        return answer;
    }

    private static long firstTrue(long lo, long hi, LongPredicate predicate) {
        while (lo<hi) {
            long mid = lo+(hi-lo)/2;
            if (predicate.test(mid)) hi=mid;
            else lo=mid+1;
        }
        return lo;
    }

    private static long[] prefix(int[] a) {
        long[] sums = new long[a.length+1];
        for (int i=0;i<a.length;i++) sums[i+1]=sums[i]+a[i];
        return sums;
    }

    private static int shortest(int[] a, int k) {
        long[] sums = prefix(a);
        var q = new ArrayDeque<Integer>();
        int best = a.length+1;
        for (int i=0;i<sums.length;i++) {
            while (!q.isEmpty() && sums[i]-sums[q.getFirst()]>=k) best=Math.min(best,i-q.removeFirst());
            while (!q.isEmpty() && sums[i]<=sums[q.getLast()]) q.removeLast();
            q.addLast(i);
        }
        return best>a.length ? -1 : best;
    }

    private static long segments(int[] a, int k) {
        // best[j] may end anywhere. ending[j] must use the current position.
        long[] best = new long[k+1], ending = new long[k+1];
        Arrays.fill(best,Long.MIN_VALUE/2);
        Arrays.fill(ending,Long.MIN_VALUE/2);
        best[0]=0;
        for (int x : a) for (int j=k;j>0;j--) {
            ending[j]=Math.max(ending[j],best[j-1])+x;
            best[j]=Math.max(best[j],ending[j]);
        }
        return best[k];
    }

    private static long increasing(int[] a, int k) {
        int[] order = sorted(a);
        var counts = new Fenwick[k+1];
        for (int j=1;j<=k;j++) counts[j]=new Fenwick(a.length);
        for (int x : a) {
            int rank = Arrays.binarySearch(order,x)+1;
            for (int j=k;j>1;j--) counts[j].add(rank,counts[j-1].sum(rank-1)%1_000_000_007);
            counts[1].add(rank,1);
        }
        return counts[k].sum(a.length)%1_000_000_007;
    }

    private static long merge(int[] a) {
        long[] sums = prefix(a);
        long[][] cost = new long[a.length][a.length];
        for (int width=2;width<=a.length;width++) for (int l=0;l+width<=a.length;l++) {
            int r = l+width-1;
            long best = Long.MAX_VALUE;
            for (int i=l;i<r;i++) best=Math.min(best,cost[l][i]+cost[i+1][r]);
            cost[l][r]=best+sums[r+1]-sums[l];
        }
        return cost[0][a.length-1];
    }

    private record Fenwick(long[] tree) {
        Fenwick(int n) { this(new long[n+1]); }
        void add(int i, long delta) {
            for (;i<tree.length;i+=i&-i) tree[i]+=delta;
        }
        long sum(int i) {
            long value=0;
            for (;i>0;i-=i&-i) value+=tree[i];
            return value;
        }
    }
}
