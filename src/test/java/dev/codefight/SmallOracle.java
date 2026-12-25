package dev.codefight;

import java.util.*;
import java.util.stream.IntStream;

import static dev.codefight.ProblemBank.Generator.*;

/** Exponential checks deliberately restricted to tiny arrays. */
final class SmallOracle {
    private SmallOracle() {}

    static long solve(ProblemBank.Generator g, int[] a, int k) {
        int n=a.length;
        if (n>7) throw new IllegalArgumentException("Tiny cases only");
        var values=Arrays.stream(a).boxed().toList();
        var indices=IntStream.range(0,n);
        return switch (g) {
            case ABOVE -> values.stream().filter(x->x>k).count();
            case REPEAT -> indices.filter(i->values.indexOf(a[i])<i).findFirst().orElse(-1);
            case GAP -> indices.skip(1).map(i->Math.abs(a[i]-a[i-1])).max().orElse(0);
            case DISTINCT -> new HashSet<>(values).size();
            case PARITY -> IntStream.range(0,2).map(b->(int)IntStream.range(0,n)
                    .filter(i->Math.floorMod(a[i],2)!=(i+b)%2).count()).min().orElseThrow();
            case BALANCE -> indices.filter(i->sum(a,0,i)==sum(a,i+1,n)).findFirst().orElse(-1);
            case PEAKS -> indices.filter(i->i>0 && i+1<n && a[i-1]<a[i] && a[i+1]<a[i]).count();
            case MERGE -> merge(Arrays.stream(a).asLongStream().toArray());
            case PARTITION -> partition(a,0,k);
            case SEGMENTS -> segments(a,0,k);
            case SPACING, INCREASING, LIS, TOP -> subsets(g,a,k);
            case PAIRS, INVERSIONS, DISTANCE, KTH, NEXT -> pairs(g,a,k);
            default -> intervals(g,a,k);
        };
    }

    private static long sum(int[] a,int l,int r) {
        return Arrays.stream(a,l,r).asLongStream().sum();
    }

    private static long pairs(ProblemBank.Generator g,int[] a,int k) {
        List<Integer> distances=new ArrayList<>();
        Set<Integer> lower=new HashSet<>();
        long result=0;
        for (int i=0;i<a.length;i++) {
            for (int j=i+1;j<a.length;j++) {
                int d=Math.abs(a[i]-a[j]);
                if (g==NEXT && a[i]<a[j]) { result+=j-i; break; }
                if (g==PAIRS && a[i]+a[j]==k || g==INVERSIONS && a[i]>a[j]) result++;
                if (g==DISTANCE && d==k) lower.add(Math.min(a[i],a[j]));
                if (g==KTH) distances.add(d);
            }
        }
        if (g==DISTANCE) return lower.size();
        if (g==KTH) return distances.stream().sorted().toList().get(k-1);
        return result;
    }

    private static long subsets(ProblemBank.Generator g,int[] a,int k) {
        long result=g==TOP ? Long.MIN_VALUE : 0;
        for (int mask=1;mask<(1<<a.length);mask++) {
            List<Integer> selected=new ArrayList<>();
            for (int j=0;j<a.length;j++) if ((mask & (1<<j))!=0) selected.add(a[j]);
            if (g!=LIS && selected.size()!=k) continue;
            if (g==TOP) result=Math.max(result,selected.stream().mapToLong(x->x).sum());
            if (g==SPACING) {
                int min=Integer.MAX_VALUE;
                for (int i=0;i<k;i++) for (int j=0;j<i;j++)
                    min=Math.min(min,Math.abs(selected.get(i)-selected.get(j)));
                result=Math.max(result,min);
            }
            if (new ArrayList<>(new TreeSet<>(selected)).equals(selected)) {
                if (g==LIS) result=Math.max(result,selected.size());
                if (g==INCREASING) result++;
            }
        }
        return result;
    }

    private static long intervals(ProblemBank.Generator g,int[] a,int k) {
        int n=a.length, good=(int)Arrays.stream(a).filter(x->x<=k).count();
        long ans=switch (g) {
            case TWINS, WINDOW -> Long.MIN_VALUE;
            case GROUP -> good;
            case SHORTEST -> n+1;
            default -> 0;
        };
        for (int l=0;l<n;l++) for (int r=l+1;r<=n;r++) {
            int len=r-l;
            int[] sorted=Arrays.stream(a,l,r).sorted().toArray();
            long distinct=Arrays.stream(sorted).distinct().count();
            switch (g) {
                case TARGET -> { if (sum(a,l,r)==k) ans++; }
                case WINDOW -> { if (len==k) ans=Math.max(ans,sum(a,l,r)); }
                case STREAK -> { if (sorted[0]==k && sorted[len-1]==k) ans=Math.max(ans,len); }
                case LIMITED -> { if (distinct<=k) ans=Math.max(ans,len); }
                case GROUP -> { if (len==good) ans=Math.min(ans,Arrays.stream(sorted).filter(x->x>k).count()); }
                case TWINS -> {
                    if (len==k) for (int s=r;s+k<=n;s++) ans=Math.max(ans,sum(a,l,r)+sum(a,s,s+k));
                }
                case SHORTEST -> { if (sum(a,l,r)>=k) ans=Math.min(ans,len); }
                case EXACT -> { if (distinct==k) ans++; }
                case MINIMA -> ans+=sorted[0];
                case MAXIMA -> { if (len==k) ans+=sorted[len-1]; }
                case MEDIAN -> { if (sorted[(len-1)/2]>=k) ans++; }
                default -> throw new AssertionError(g);
            }
        }
        return g==SHORTEST && ans>n ? -1 : ans;
    }

    private static long partition(int[] a,int from,int k) {
        if (k==1) return sum(a,from,a.length);
        long best=Long.MAX_VALUE;
        for (int i=from+1;i<=a.length-k+1;i++)
            best=Math.min(best,Math.max(sum(a,from,i),partition(a,i,k-1)));
        return best;
    }

    private static long segments(int[] a,int from,int k) {
        if (k==0) return 0;
        long best=Long.MIN_VALUE;
        for (int i=from;i<=a.length-k;i++) for (int j=i+1;j<=a.length-k+1;j++)
            best=Math.max(best,sum(a,i,j)+segments(a,j,k-1));
        return best;
    }

    private static long merge(long[] a) {
        if (a.length==1) return 0;
        long best=Long.MAX_VALUE;
        for (int i=0;i<a.length-1;i++) {
            long[] next=Arrays.copyOf(a,a.length-1);
            next[i]+=a[i+1];
            System.arraycopy(a,i+2,next,i+1,a.length-i-2);
            best=Math.min(best,next[i]+merge(next));
        }
        return best;
    }
}
