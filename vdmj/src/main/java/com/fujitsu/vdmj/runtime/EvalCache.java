package com.fujitsu.vdmj.runtime;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fujitsu.vdmj.Settings;
import com.fujitsu.vdmj.config.Properties;
import com.fujitsu.vdmj.in.patterns.INIdentifierPattern;
import com.fujitsu.vdmj.in.patterns.INIgnorePattern;
import com.fujitsu.vdmj.in.patterns.INPattern;
import com.fujitsu.vdmj.in.patterns.INPatternList;
import com.fujitsu.vdmj.in.patterns.INRecordPattern;
import com.fujitsu.vdmj.lex.Dialect;
import com.fujitsu.vdmj.tc.lex.TCNameToken;
import com.fujitsu.vdmj.values.ContentIds;
import com.fujitsu.vdmj.values.FieldMap;
import com.fujitsu.vdmj.values.InvariantValue;
import com.fujitsu.vdmj.values.NameValuePairList;
import com.fujitsu.vdmj.values.RecordValue;
import com.fujitsu.vdmj.values.Value;
import com.fujitsu.vdmj.values.ValueList;

/**
 * Remembers the results of pure evaluations, keyed by the parts of the inputs that the
 * evaluation actually read. Enabled by -Dvdmj.evalcache=true, for VDM-SL evaluation on a
 * single thread. Coverage and breakpoint hits are not counted for remembered results.
 */
public final class EvalCache
{
	private static final int SHAPE = 255;
	private static final int MAX_FIELDS = 253;
	private static final int MAX_ENTRIES = 1 << 19;
	private static final int TRIAL = 1024;
	private static final int MIN_YIELD = 16;

	private static boolean enabled = Boolean.getBoolean("vdmj.evalcache");
	private static Frame top = null;
	private static int measuring = 0;

	private Object root = null;
	private int entries = 0;
	private int calls = 0;
	private int hits = 0;
	private boolean useless = false;
	private int settings = settings();
	private Frame spare = null;
	private TCNameToken[] names = null;
	private boolean covering = false;

	/** Evaluates one combination, given by an index into the choices of each quantifier. */
	public interface Combination
	{
		void eval(int[] choice);
	}

	/** Totals over every combination, as if each had been evaluated. */
	public static final class Coverage
	{
		public long count = 0;
		public long flagged = 0;
		public boolean undefined = false;
	}

	private static final class Uncoverable extends RuntimeException
	{
		private static final long serialVersionUID = 1L;

		private Uncoverable()
		{
			super(null, null, false, false);
		}
	}

	private final class Walk
	{
		private final List<List<NameValuePairList>> choices;
		private final Combination combination;
		private final Coverage coverage = new Coverage();
		private final int[] quantifier;
		private final int[] position;
		private final Value[] fixed;
		private final Map<Integer, int[]> ids = new HashMap<>();

		private Walk(Context outer, List<List<NameValuePairList>> choices, Combination combination)
		{
			this.choices = choices;
			this.combination = combination;
			this.quantifier = new int[names.length];
			this.position = new int[names.length];
			this.fixed = new Value[names.length];

			for (int r = 0; r < names.length; r++)
			{
				quantifier[r] = -1;

				for (int q = 0; q < choices.size(); q++)
				{
					NameValuePairList pairs = choices.get(q).get(0);

					for (int p = 0; p < pairs.size(); p++)
					{
						if (pairs.get(p).name.equals(names[r]))
						{
							if (quantifier[r] >= 0)
							{
								throw new Uncoverable();
							}

							quantifier[r] = q;
							position[r] = p;
						}
					}
				}

				for (int other = 0; other < r; other++)
				{
					if (names[other].equals(names[r]))
					{
						throw new Uncoverable();
					}
				}

				if (quantifier[r] < 0)
				{
					fixed[r] = outer.check(names[r]);
				}
			}
		}

		private int id(int code, int choice)
		{
			int r = code >> 8;

			if (quantifier[r] < 0)
			{
				return id(fixed[r], code & 255);
			}

			int[] known = ids.get(code);

			if (known == null)
			{
				known = new int[choices.get(quantifier[r]).size()];
				ids.put(code, known);
			}

			if (known[choice] == 0)
			{
				NameValuePairList pairs = choices.get(quantifier[r]).get(choice);

				if (pairs.size() <= position[r] || !pairs.get(position[r]).name.equals(names[r]))
				{
					throw new Uncoverable();
				}

				known[choice] = id(pairs.get(position[r]).value, code & 255);
			}

			return known[choice];
		}

		private int id(Value v, int part)
		{
			RecordValue rv = record(v);
			int id = part == SHAPE ? (rv != null ? ContentIds.shape(v) : 1) :
				part == 0 ? v.contentId() : rv.fieldmap.elementAt(part - 1).value.contentId();

			if (id == ContentIds.NONE)
			{
				throw new Uncoverable();
			}

			return id;
		}

		private Object child(Node node, int id, int[][] sets)
		{
			Object child = node.get(id);

			if (child == null)
			{
				int[] choice = new int[sets.length];

				for (int q = 0; q < sets.length; q++)
				{
					choice[q] = sets[q][0];
				}

				combination.eval(choice);
				child = node.get(id);

				if (child == null)
				{
					throw new Uncoverable();
				}
			}

			return child;
		}

		private void visit(Object at, int[][] sets)
		{
			while (at instanceof Node)
			{
				Node node = (Node)at;
				int q = quantifier[node.code >> 8];
				int first = id(node.code, q < 0 ? 0 : sets[q][0]);
				int same = 1;

				while (q >= 0 && same < sets[q].length && id(node.code, sets[q][same]) == first)
				{
					same++;
				}

				if (q < 0 || same == sets[q].length)
				{
					at = child(node, first, sets);
					continue;
				}

				Map<Integer, int[]> groups = new LinkedHashMap<>();
				Map<Integer, Integer> sizes = new HashMap<>();

				for (int choice: sets[q])
				{
					int id = id(node.code, choice);
					int size = sizes.getOrDefault(id, 0);
					int[] group = groups.get(id);

					if (group == null || size == group.length)
					{
						group = group == null ? new int[4] : Arrays.copyOf(group, 2 * size);
						groups.put(id, group);
					}

					group[size] = choice;
					sizes.put(id, size + 1);
				}

				for (Map.Entry<Integer, int[]> group: groups.entrySet())
				{
					int[][] part = sets.clone();
					part[q] = Arrays.copyOf(group.getValue(), sizes.get(group.getKey()));
					visit(child(node, group.getKey(), part), part);
				}

				return;
			}

			long count = 1;

			for (int[] set: sets)
			{
				count *= set.length;
			}

			Entry entry = (Entry)at;
			coverage.count += count;
			coverage.flagged += entry.flag ? count : 0;
			coverage.undefined |= entry.value.isUndefined();
		}
	}

	/**
	 * Evaluate enough combinations to know the result of all of them, or return null if
	 * they have to be evaluated one by one. Every combination must open this cache.
	 */
	public Coverage cover(Context outer, List<List<NameValuePairList>> choices, Combination combination)
	{
		boolean was = covering;
		covering = true;

		try
		{
			int[][] sets = new int[choices.size()][];

			for (int q = 0; q < sets.length; q++)
			{
				sets[q] = new int[choices.get(q).size()];

				for (int i = 0; i < sets[q].length; i++)
				{
					sets[q][i] = i;
				}
			}

			if (root == null)
			{
				combination.eval(new int[sets.length]);
			}

			if (root == null || names == null)
			{
				return null;
			}

			Walk walk = new Walk(outer, choices, combination);
			walk.visit(root, sets);
			return walk.coverage;
		}
		catch (Uncoverable e)
		{
			return null;
		}
		finally
		{
			covering = was;
		}
	}

	private static final class Entry
	{
		private final Value value;
		private final boolean flag;

		private Entry(Value value, boolean flag)
		{
			this.value = value;
			this.flag = flag;
		}
	}

	private static final class Node
	{
		private final int code;
		private int[] keys = new int[4];
		private Object[] children = new Object[4];
		private int size = 0;

		private Node(int code)
		{
			this.code = code;
		}

		private Object get(int id)
		{
			int mask = keys.length - 1;

			for (int i = spread(id) & mask; keys[i] != 0; i = (i + 1) & mask)
			{
				if (keys[i] == id)
				{
					return children[i];
				}
			}

			return null;
		}

		private void put(int id, Object child)
		{
			if (2 * (size + 1) > keys.length)
			{
				int[] oldKeys = keys;
				Object[] oldChildren = children;
				keys = new int[2 * oldKeys.length];
				children = new Object[keys.length];

				for (int i = 0; i < oldKeys.length; i++)
				{
					if (oldKeys[i] != 0)
					{
						place(oldKeys[i], oldChildren[i]);
					}
				}
			}

			place(id, child);
			size++;
		}

		private void place(int id, Object child)
		{
			int mask = keys.length - 1;
			int i = spread(id) & mask;

			while (keys[i] != 0)
			{
				i = (i + 1) & mask;
			}

			keys[i] = id;
			children[i] = child;
		}

		private static int spread(int id)
		{
			int h = id * 0x9E3779B9;
			return h ^ (h >>> 16);
		}
	}

	public static final class Frame
	{
		private final EvalCache cache;
		private final boolean lazy;
		private Value[] roots = new Value[8];
		private RecordValue[] records = new RecordValue[8];
		private int size = 0;
		private int[] reads = new int[16];
		private int readCount = 0;
		private Value[] boundValues = new Value[16];
		private int[] boundCodes = new int[16];
		private int boundCount = 0;
		private final List<RecordValue> composed = new ArrayList<>();
		private final List<int[][]> composedCodes = new ArrayList<>();
		private FieldMap pending = null;
		private RecordValue[] pendingSources = null;
		private boolean impure = false;
		private boolean overridden = false;
		private boolean flag = false;
		private Frame outer = null;

		private Frame(EvalCache cache, boolean lazy)
		{
			this.cache = cache;
			this.lazy = lazy;
		}

		private void reset()
		{
			Arrays.fill(roots, 0, size, null);
			Arrays.fill(records, 0, size, null);
			Arrays.fill(boundValues, 0, boundCount, null);
			size = readCount = boundCount = 0;
			composed.clear();
			composedCodes.clear();
			pending = null;
			pendingSources = null;
			impure = overridden = flag = false;
			outer = null;
		}

		private void root(Value v)
		{
			if (size == roots.length)
			{
				roots = Arrays.copyOf(roots, 2 * size);
				records = Arrays.copyOf(records, 2 * size);
			}

			roots[size] = v;
			records[size++] = record(v);
		}

		private int id(int code)
		{
			int r = code >> 8;
			int part = code & 255;

			if (part == SHAPE)
			{
				return records[r] != null ? ContentIds.shape(roots[r]) : lazy ? 1 : roots[r].contentId();
			}

			return part == 0 ? roots[r].contentId() : records[r].fieldmap.elementAt(part - 1).value.contentId();
		}

		public Value find()
		{
			cache.calls++;
			Object at = cache.root;

			while (at != null)
			{
				if (at instanceof Entry)
				{
					cache.hits++;
					flag = ((Entry)at).flag;
					return ((Entry)at).value;
				}

				Node node = (Node)at;
				int id = id(node.code);

				if (id == ContentIds.NONE)
				{
					break;
				}

				reads(node.code);
				at = node.get(id);
			}

			readCount = 0;
			return null;
		}

		public boolean flag()
		{
			return flag;
		}

		public void hit()
		{
			propagate(top);
			release();
		}

		private void release()
		{
			reset();
			cache.spare = this;
		}

		public void push()
		{
			for (int r = 0; r < size; r++)
			{
				reads(r << 8 | SHAPE);

				if (lazy && records[r] == null)
				{
					bind(roots[r], r << 8);
				}
			}

			outer = top;
			top = this;
		}

		public void pop(Value result, boolean flag)
		{
			Frame to = outer;
			top = to;

			if (result == null)
			{
				if (to != null)
				{
					for (int r = 0; r < size; r++)
					{
						to.whole(records[r]);
					}
				}
			}
			else
			{
				if (!impure && (lazy || !overridden && result.contentId() != ContentIds.NONE))
				{
					cache.insert(this, new Entry(result, flag));
				}

				propagate(to);
			}

			if (to != null)
			{
				to.impure |= impure;
				to.overridden |= overridden;
			}

			release();
		}

		private void propagate(Frame to)
		{
			if (to == null)
			{
				return;
			}

			for (int i = 0; i < readCount; i++)
			{
				int part = reads[i] & 255;

				if (part != SHAPE && part != 0)
				{
					to.field(records[reads[i] >> 8], part - 1);
				}
			}
		}

		private void reads(int code)
		{
			for (int i = 0; i < readCount; i++)
			{
				if (reads[i] == code)
				{
					return;
				}
			}

			if (readCount == reads.length)
			{
				reads = Arrays.copyOf(reads, 2 * readCount);
			}

			reads[readCount++] = code;
		}

		private void bind(Value v, int code)
		{
			if (boundCount == boundValues.length)
			{
				boundValues = Arrays.copyOf(boundValues, 2 * boundCount);
				boundCodes = Arrays.copyOf(boundCodes, 2 * boundCount);
			}

			boundValues[boundCount] = v;
			boundCodes[boundCount++] = code;
		}

		private void bound(Value v)
		{
			for (int i = 0; i < boundCount; i++)
			{
				if (boundValues[i] == v)
				{
					reads(boundCodes[i]);
				}
			}
		}

		private void field(RecordValue rv, int index)
		{
			for (int r = 0; r < size; r++)
			{
				if (records[r] == rv)
				{
					reads(r << 8 | index + 1);
				}
			}

			for (int i = 0; i < composed.size(); i++)
			{
				if (composed.get(i) == rv)
				{
					for (int code: composedCodes.get(i)[index])
					{
						reads(code);
					}
				}
			}
		}

		private void whole(RecordValue rv)
		{
			if (rv != null)
			{
				for (int i = 0; i < rv.fieldmap.size(); i++)
				{
					field(rv, i);
				}
			}
		}

		private int[] codes(RecordValue rv, int index)
		{
			int[] codes = new int[0];

			for (int r = 0; r < size; r++)
			{
				if (records[r] == rv)
				{
					codes = Arrays.copyOf(codes, codes.length + 1);
					codes[codes.length - 1] = r << 8 | index + 1;
				}
			}

			for (int i = 0; i < composed.size(); i++)
			{
				if (composed.get(i) == rv)
				{
					int[] more = composedCodes.get(i)[index];
					int old = codes.length;
					codes = Arrays.copyOf(codes, old + more.length);
					System.arraycopy(more, 0, codes, old, more.length);
				}
			}

			return codes;
		}

		public void parameter(int index, INPattern pattern, Value converted)
		{
			RecordValue rv = records[index];

			if (rv == null || converted == roots[index] &&
				(pattern instanceof INIdentifierPattern || pattern instanceof INIgnorePattern))
			{
				return;
			}

			if (converted != roots[index] || !(pattern instanceof INRecordPattern) || !simple(((INRecordPattern)pattern).plist))
			{
				whole(rv);
				return;
			}

			INPatternList fields = ((INRecordPattern)pattern).plist;

			for (int i = 0; i < fields.size(); i++)
			{
				if (fields.get(i) instanceof INIdentifierPattern)
				{
					bind(rv.fieldmap.elementAt(i).value, index << 8 | i + 1);
				}
			}
		}

		private static boolean simple(INPatternList patterns)
		{
			for (int i = 0; i < patterns.size(); i++)
			{
				if (patterns.get(i) instanceof INIgnorePattern)
				{
					continue;
				}

				if (!(patterns.get(i) instanceof INIdentifierPattern))
				{
					return false;
				}

				for (int j = 0; j < i; j++)
				{
					if (patterns.get(j) instanceof INIdentifierPattern &&
						((INIdentifierPattern)patterns.get(j)).name.equals(((INIdentifierPattern)patterns.get(i)).name))
					{
						return false;
					}
				}
			}

			return true;
		}
	}

	private static RecordValue record(Value v)
	{
		while (v instanceof InvariantValue)
		{
			v = ((InvariantValue)v).getValue();
		}

		return v.getClass() == RecordValue.class && ((RecordValue)v).fieldmap.size() <= MAX_FIELDS ? (RecordValue)v : null;
	}

	private static int settings()
	{
		return (Settings.invchecks ? 1 : 0) | (Settings.prechecks ? 2 : 0) | (Settings.postchecks ? 4 : 0) |
			(Settings.measureChecks ? 8 : 0) | (Settings.dynamictypechecks ? 16 : 0) | (Properties.in_undefined_evals ? 32 : 0);
	}

	public static boolean isEnabled()
	{
		return enabled && Settings.dialect == Dialect.VDM_SL;
	}

	public static void setEnabled(boolean on)
	{
		enabled = on;
	}

	private Frame frame(boolean lazy)
	{
		if (!covering && calls >= TRIAL && (calls & TRIAL - 1) == 0 && (long)hits * MIN_YIELD < calls)
		{
			useless = true;
			root = null;
		}

		if (useless || measuring > 0)
		{
			return null;
		}

		int now = settings();

		if (now != settings)
		{
			settings = now;
			root = null;
			entries = 0;
		}

		Frame frame = spare;
		spare = null;
		return frame == null ? new Frame(this, lazy) : frame;
	}

	public Frame open(ValueList args)
	{
		Frame frame = frame(false);

		if (frame != null)
		{
			for (int i = 0; i < args.size(); i++)
			{
				frame.root(args.get(i));
			}
		}

		return frame;
	}

	public Frame open(Context ctxt)
	{
		Frame frame = isEnabled() ? frame(true) : null;

		if (frame == null)
		{
			return null;
		}

		boolean first = names == null;
		List<TCNameToken> found = first ? new ArrayList<>() : null;

		for (Context c = ctxt; c != null && !(c instanceof RootContext); c = c.outer)
		{
			for (Map.Entry<TCNameToken, Value> entry: c.entrySet())
			{
				if (first)
				{
					found.add(entry.getKey());
				}
				else if (frame.size == names.length ||
					names[frame.size] != entry.getKey() && !names[frame.size].equals(entry.getKey()))
				{
					frame.release();
					return null;
				}

				frame.root(entry.getValue());
			}
		}

		if (first)
		{
			names = found.toArray(new TCNameToken[0]);
		}
		else if (frame.size != names.length)
		{
			frame.release();
			return null;
		}

		return frame;
	}

	private void insert(Frame frame, Entry entry)
	{
		if (entries >= MAX_ENTRIES)
		{
			root = null;
			entries = 0;
		}

		boolean[] used = new boolean[frame.readCount];
		Node parent = null;
		int key = 0;
		Object at = root;

		while (true)
		{
			if (at instanceof Entry)
			{
				return;
			}

			Node node = (Node)at;

			if (node == null)
			{
				int next = 0;

				while (next < used.length && used[next])
				{
					next++;
				}

				Object added = next == used.length ? entry : (node = new Node(frame.reads[next]));

				if (parent == null)
				{
					root = added;
				}
				else
				{
					parent.put(key, added);
				}

				if (added == entry)
				{
					entries++;
					return;
				}
			}

			for (int i = 0; i < used.length; i++)
			{
				used[i] |= frame.reads[i] == node.code;
			}

			key = frame.id(node.code);

			if (key == ContentIds.NONE)
			{
				return;
			}

			parent = node;
			at = node.get(key);
		}
	}

	public static void variable(Value v)
	{
		if (top != null)
		{
			top.whole(record(v));
			top.bound(v);
		}
	}

	public static void peeked(Value v)
	{
		if (top != null)
		{
			top.bound(v);
		}
	}

	public static void field(RecordValue rv, String name)
	{
		if (top != null)
		{
			for (int i = 0; i < rv.fieldmap.size(); i++)
			{
				if (rv.fieldmap.elementAt(i).name.equals(name))
				{
					top.field(rv, i);
					return;
				}
			}
		}
	}

	public static void expanded(RecordValue rv)
	{
		if (top != null)
		{
			for (int i = 0; i < rv.fieldmap.size(); i++)
			{
				for (int code: top.codes(rv, i))
				{
					top.bind(rv.fieldmap.elementAt(i).value, code);
				}
			}
		}
	}

	public static void whole(ValueList values)
	{
		if (top != null)
		{
			for (int i = 0; i < values.size(); i++)
			{
				top.whole(record(values.get(i)));
			}
		}
	}

	public static void whole(RecordValue rv)
	{
		if (top != null)
		{
			top.whole(rv);
		}
	}

	/**
	 * Announce that the next record built from "fields" takes field i unchanged from sources[i].
	 */
	public static void compose(FieldMap fields, RecordValue... sources)
	{
		if (top != null)
		{
			top.pending = fields;
			top.pendingSources = sources;
		}
	}

	public static void composed(FieldMap fields, RecordValue made)
	{
		if (top != null && top.pending == fields)
		{
			int[][] codes = new int[made.fieldmap.size()][];

			for (int i = 0; i < codes.length; i++)
			{
				codes[i] = top.codes(top.pendingSources[i], i);
			}

			top.composed.add(made);
			top.composedCodes.add(codes);
			top.pending = null;
			top.pendingSources = null;
		}
	}

	public static void impure()
	{
		if (top != null)
		{
			top.impure = true;
		}
	}

	public static void overridden()
	{
		if (top != null)
		{
			top.overridden = true;
		}
	}

	public static void measuring(boolean on)
	{
		measuring += on ? 1 : -1;
	}
}
