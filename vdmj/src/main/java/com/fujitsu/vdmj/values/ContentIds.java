package com.fujitsu.vdmj.values;

import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;

import com.fujitsu.vdmj.tc.lex.TCNameToken;
import com.fujitsu.vdmj.tc.types.TCInvariantType;
import com.fujitsu.vdmj.tc.types.TCNamedType;
import com.fujitsu.vdmj.tc.types.TCRecordType;

public final class ContentIds
{
	public static final int NONE = -1;

	private static final int LIMIT = 1 << 21;
	private static final int BOOLEAN = 1, CHARACTER = 2, QUOTE = 3, NIL = 4, REAL = 5, RATIONAL = 6,
		INTEGER = 7, NATURAL = 8, NATURAL_ONE = 9, TOKEN = 10, SEQ = 11, SORTED_SET = 12,
		UNSORTED_SET = 13, MAP = 14, TUPLE = 15, FIRST_TYPE = 100;

	private static final Map<Key, Integer> IDS = new HashMap<>();
	private static final Map<String, Integer> STRINGS = new HashMap<>();
	private static final Map<TCInvariantType, Integer> TYPES = new IdentityHashMap<>();
	private static final Map<String, Integer> TYPE_NAMES = new HashMap<>();
	private static int next = 1;

	private static final class Key
	{
		private final int tag;
		private final int[] parts;
		private final int hash;

		private Key(int tag, int... parts)
		{
			this.tag = tag;
			this.parts = parts;
			this.hash = 31 * tag + Arrays.hashCode(parts);
		}

		@Override
		public boolean equals(Object other)
		{
			return other instanceof Key && ((Key)other).tag == tag && Arrays.equals(((Key)other).parts, parts);
		}

		@Override
		public int hashCode()
		{
			return hash;
		}
	}

	private ContentIds()
	{
	}

	static int compute(Value v)
	{
		Class<?> type = v.getClass();

		if (type == BooleanValue.class) return id(BOOLEAN, ((BooleanValue)v).value ? 1 : 0);
		if (type == CharacterValue.class) return id(CHARACTER, ((CharacterValue)v).unicode);
		if (type == QuoteValue.class) return id(QUOTE, string(((QuoteValue)v).value));
		if (type == NilValue.class) return id(NIL);
		if (type == RealValue.class) return wide(REAL, Double.doubleToLongBits(((RealValue)v).value));
		if (type == RationalValue.class) return wide(RATIONAL, Double.doubleToLongBits(((RationalValue)v).value));
		if (type == IntegerValue.class) return wide(INTEGER, ((IntegerValue)v).longVal);
		if (type == NaturalValue.class) return wide(NATURAL, ((NaturalValue)v).longVal);
		if (type == NaturalOneValue.class) return wide(NATURAL_ONE, ((NaturalOneValue)v).longVal);
		if (type == TokenValue.class) return wrapped(TOKEN, ((TokenValue)v).getToken());
		if (type == SeqValue.class) return all(SEQ, ((SeqValue)v).values);
		if (type == TupleValue.class) return all(TUPLE, ((TupleValue)v).values);

		if (type == SetValue.class)
		{
			ValueSet values = ((SetValue)v).values;
			return all(values.isSorted() ? SORTED_SET : UNSORTED_SET, values);
		}

		if (type == MapValue.class) return map(((MapValue)v).values);

		if (type == InvariantValue.class)
		{
			InvariantValue iv = (InvariantValue)v;
			return wrapped(tag(iv.type), iv.getValue());
		}

		if (type == RecordValue.class) return record((RecordValue)v);

		return NONE;
	}

	static boolean stable(Value v)
	{
		return !(v instanceof MapValue && ((MapValue)v).values.isEmpty()
			|| v instanceof SetValue && ((SetValue)v).values.isEmpty()
			|| v instanceof SeqValue && ((SeqValue)v).values.isEmpty());
	}

	public static int shape(Value v)
	{
		if (v.getClass() == RecordValue.class)
		{
			RecordValue rv = (RecordValue)v;

			if (rv.shapeId == 0)
			{
				rv.shapeId = id(tag(rv.type), rv.equality == null ? 0 : 1);
			}

			return rv.shapeId;
		}

		if (v.getClass() == InvariantValue.class)
		{
			InvariantValue iv = (InvariantValue)v;

			if (iv.shapeId == 0)
			{
				int inner = shape(iv.getValue());
				iv.shapeId = inner == NONE ? NONE : id(tag(iv.type), inner);
			}

			return iv.shapeId;
		}

		return NONE;
	}

	private static int id(int tag, int... parts)
	{
		Key key = new Key(tag, parts);
		Integer known = IDS.get(key);

		if (known != null)
		{
			return known;
		}

		if (IDS.size() >= LIMIT)
		{
			IDS.clear();
		}

		IDS.put(key, next);
		return next++;
	}

	private static int wide(int tag, long value)
	{
		return id(tag, (int)(value >>> 32), (int)value);
	}

	private static int wrapped(int tag, Value inner)
	{
		int id = inner.contentId();
		return id == NONE ? NONE : id(tag, id);
	}

	private static int all(int tag, java.util.List<Value> values)
	{
		int[] parts = new int[values.size()];

		for (int i = 0; i < parts.length; i++)
		{
			if ((parts[i] = values.get(i).contentId()) == NONE)
			{
				return NONE;
			}
		}

		return id(tag, parts);
	}

	private static int map(ValueMap values)
	{
		int[] parts = new int[2 * values.size()];
		int i = 0;

		for (Map.Entry<Value, Value> entry: values.entrySet())
		{
			int key = entry.getKey().contentId();
			int value = entry.getValue().contentId();

			if (key == NONE || value == NONE)
			{
				return NONE;
			}

			parts[i++] = key;
			parts[i++] = value;
		}

		return id(MAP, parts);
	}

	private static int record(RecordValue rv)
	{
		int size = rv.fieldmap.size();
		int[] parts = new int[size + 1];
		parts[size] = rv.equality == null ? 0 : 1;

		for (int i = 0; i < size; i++)
		{
			if ((parts[i] = rv.fieldmap.get(i).value.contentId()) == NONE)
			{
				return NONE;
			}
		}

		return id(tag(rv.type), parts);
	}

	private static int string(String value)
	{
		Integer known = STRINGS.get(value);

		if (known == null)
		{
			STRINGS.put(value, known = STRINGS.size() + 1);
		}

		return known;
	}

	private static int tag(TCInvariantType type)
	{
		Integer known = TYPES.get(type);

		if (known == null)
		{
			if (TYPES.size() >= LIMIT)
			{
				TYPES.clear();
			}

			TCNameToken name = type instanceof TCNamedType ? ((TCNamedType)type).typename : ((TCRecordType)type).name;
			String text = type.getClass().getSimpleName() + " " + name.getModule() + "`" + name.getName() + " " + type.isMaximal();
			known = TYPE_NAMES.get(text);

			if (known == null)
			{
				TYPE_NAMES.put(text, known = FIRST_TYPE + TYPE_NAMES.size());
			}

			TYPES.put(type, known);
		}

		return known;
	}
}
