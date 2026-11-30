package app.plainpdf;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Everything the user changed in the open file: annotations per page, page
 * rotations and deleted pages, with undo/redo. The original file is never
 * touched until Save, which bakes all of this in.
 */
final class Doc {
    final int pageCount;
    /** Pages still in the document, as original page indices, in order. */
    final ArrayList<Integer> order;
    /** Clockwise rotation added in this app, per original page. */
    final int[] extraRot;
    private final ArrayList<ArrayList<Annot>> annots;

    private final ArrayDeque<Edit> undo = new ArrayDeque<>();
    private final ArrayDeque<Edit> redo = new ArrayDeque<>();
    private Edit saved;

    Doc(int pageCount) {
        this.pageCount = pageCount;
        order = new ArrayList<>(pageCount);
        for (int i = 0; i < pageCount; i++) order.add(i);
        extraRot = new int[pageCount];
        annots = new ArrayList<>(pageCount);
        for (int i = 0; i < pageCount; i++) annots.add(null);
    }

    List<Annot> annots(int page) {
        ArrayList<Annot> l = annots.get(page);
        return l == null ? Collections.emptyList() : l;
    }

    ArrayList<Annot> mutableAnnots(int page) {
        ArrayList<Annot> l = annots.get(page);
        if (l == null) {
            l = new ArrayList<>();
            annots.set(page, l);
        }
        return l;
    }

    // ---- undo / redo -------------------------------------------------------

    boolean isDirty() {
        return undo.peekFirst() != saved;
    }

    Edit marker() {
        return undo.peekFirst();
    }

    void markSaved(Edit marker) {
        saved = marker;
    }

    boolean canUndo() {
        return !undo.isEmpty();
    }

    boolean canRedo() {
        return !redo.isEmpty();
    }

    void apply(Edit e) {
        e.redo(this);
        pushDone(e);
    }

    /** Records an edit whose effect has already been applied. */
    void pushDone(Edit e) {
        undo.push(e);
        redo.clear();
    }

    boolean undo() {
        Edit e = undo.poll();
        if (e == null) return false;
        e.undo(this);
        redo.push(e);
        return true;
    }

    boolean redo() {
        Edit e = redo.poll();
        if (e == null) return false;
        e.redo(this);
        undo.push(e);
        return true;
    }

    // ---- snapshot for saving on a background thread ------------------------

    Snapshot snapshot() {
        int[] o = new int[order.size()];
        for (int i = 0; i < o.length; i++) o[i] = order.get(i);
        List<List<Annot>> a = new ArrayList<>(pageCount);
        for (int i = 0; i < pageCount; i++) {
            ArrayList<Annot> l = annots.get(i);
            a.add(l == null || l.isEmpty() ? Collections.emptyList() : new ArrayList<>(l));
        }
        return new Snapshot(pageCount, o, extraRot.clone(), a);
    }

    static final class Snapshot {
        final int pageCount;
        final int[] order;
        final int[] extraRot;
        final List<List<Annot>> annots;

        Snapshot(int pageCount, int[] order, int[] extraRot, List<List<Annot>> annots) {
            this.pageCount = pageCount;
            this.order = order;
            this.extraRot = extraRot;
            this.annots = annots;
        }

        boolean isKept(int page) {
            for (int p : order) if (p == page) return true;
            return false;
        }

        boolean hasChanges() {
            if (order.length != pageCount) return true;
            for (int r : extraRot) if (r != 0) return true;
            for (List<Annot> l : annots) if (!l.isEmpty()) return true;
            return false;
        }
    }

    // ---- edits -------------------------------------------------------------

    abstract static class Edit {
        abstract void redo(Doc d);

        abstract void undo(Doc d);
    }

    static Edit add(int page, Annot a) {
        return new Edit() {
            @Override
            void redo(Doc d) {
                d.mutableAnnots(page).add(a);
            }

            @Override
            void undo(Doc d) {
                d.mutableAnnots(page).remove(a);
            }
        };
    }

    static final class Removal {
        final int page;
        final Annot annot;
        final int index;

        Removal(int page, Annot annot, int index) {
            this.page = page;
            this.annot = annot;
            this.index = index;
        }
    }

    /** Removals recorded in the order they happened. */
    static Edit removed(List<Removal> removals) {
        final ArrayList<Removal> list = new ArrayList<>(removals);
        return new Edit() {
            @Override
            void redo(Doc d) {
                for (Removal r : list) d.mutableAnnots(r.page).remove(r.annot);
            }

            @Override
            void undo(Doc d) {
                for (int i = list.size() - 1; i >= 0; i--) {
                    Removal r = list.get(i);
                    ArrayList<Annot> l = d.mutableAnnots(r.page);
                    l.add(Math.min(r.index, l.size()), r.annot);
                }
            }
        };
    }

    static Edit replace(int page, Annot old, Annot neu) {
        return new Edit() {
            @Override
            void redo(Doc d) {
                swap(d.mutableAnnots(page), old, neu);
            }

            @Override
            void undo(Doc d) {
                swap(d.mutableAnnots(page), neu, old);
            }
        };
    }

    private static void swap(ArrayList<Annot> l, Annot from, Annot to) {
        int i = l.indexOf(from);
        if (i >= 0) l.set(i, to);
        else l.add(to);
    }

    static Edit rotate(int page, int degrees) {
        return new Edit() {
            @Override
            void redo(Doc d) {
                d.extraRot[page] = ((d.extraRot[page] + degrees) % 360 + 360) % 360;
            }

            @Override
            void undo(Doc d) {
                d.extraRot[page] = ((d.extraRot[page] - degrees) % 360 + 360) % 360;
            }
        };
    }

    static Edit deletePage(int page) {
        return new Edit() {
            int position = -1;

            @Override
            void redo(Doc d) {
                position = d.order.indexOf(page);
                if (position >= 0) d.order.remove(position);
            }

            @Override
            void undo(Doc d) {
                if (position >= 0) d.order.add(Math.min(position, d.order.size()), page);
            }
        };
    }
}
