package raccoonman.reterraforged.client.gui.widget;

import org.jetbrains.annotations.Nullable;

import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

//TODO this should be cleaned up
public class Slider extends AbstractSliderButton {
    private double min;
    private double max;
	private Component name;
	private Format format;
	@Nullable
	private Callback callback;
	private float step;
	/** Where the slider stood when an arrow key was pressed; NaN while none is. */
	private double keyFrom = Double.NaN;

    public Slider(int x, int y, int width, int height, float initialValue, float min, float max, Component name, Format format, @Nullable Callback callback) {
        super(x, y, width, height, CommonComponents.EMPTY, 0.0);
        this.name = name;
        this.format = format;
        this.min = min;
        this.max = max;
        this.value = this.getSliderValue(initialValue);
        this.callback = callback;
        this.updateMessage();
    }
    
	public void setValue(double value) {
		this.value = value;
		this.updateMessage();
	}
    
	/** Another end of the range. The slider stands at {@code actual}, or at the nearest end; it does not report that as a change. */
	public void setMax(double max, float actual) {
		this.max = Math.max(this.min, max);
		this.setValue(this.getSliderValue(actual));
	}

    public double getValue() {
    	return this.value;
    }
    
	public double getMin() {
		return this.min;
	}

	public double getMax() {
		return this.max;
	}
    
    public double getSliderValue(float value) {
		if (this.max <= this.min) return 0.0D;
    	return (Mth.clamp(value, this.min, this.max) - this.min) / (this.max - this.min);
    }
    
    public double getLerpedValue() {
    	return this.lerpValue(this.value);
    }
    
    public double lerpValue(double value) {
    	return Mth.lerp(value, this.min, this.max);
    }
    
    public double scaleValue(double value) {
        return this.format.scale(this.lerpValue(value));
    }
    
	/** The arrow keys move the slider by this much, for a setting that takes only such steps. */
	public Slider stepsOf(float step) {
		this.step = step;
		return this;
	}

	@Override
	public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
		this.keyFrom = this.step > 0 ? this.value : Double.NaN;
		try {
			return super.keyPressed(keyCode, scanCode, modifiers);
		} finally {
			this.keyFrom = Double.NaN;
		}
	}

    @Override
    public void applyValue() {
		if (!Double.isNaN(this.keyFrom)) {
			this.value = this.getSliderValue((float) (this.lerpValue(this.keyFrom) + Math.signum(this.value - this.keyFrom) * this.step));
		}
    	if(this.callback != null) {
        	this.value = this.callback.apply(this, this.value);
    	}
    }

    @Override
    protected void updateMessage() {
        this.setMessage(CommonComponents.optionNameValue(this.name, Component.literal(this.format.getMessage(this.scaleValue(this.value)))));
    }
    
    public static enum Format {
    	INT {
			@Override
			public double scale(double input) {
				// The way to a position of the slider and back can end just below the whole number it began with.
				double nearest = Math.rint(input);
				return Math.abs(input - nearest) < 1.0E-6D ? nearest : (int) input;
			}

			@Override
			public String getMessage(double input) {
				return String.valueOf((int) this.scale(input));
			}
		},
    	FLOAT {
			@Override
			public double scale(double input) {
				return input;
			}

			@Override
			public String getMessage(double input) {
				return String.format("%.3f", input);
			}
		},
		// Whole percent, to the nearest, so that a value set by its number comes back as that number.
		PERCENT {
			@Override
			public double scale(double input) {
				return Math.round(input);
			}

			@Override
			public String getMessage(double input) {
				return Math.round(input) + "%";
			}
		};
    	
    	public abstract double scale(double input);
    	
    	public abstract String getMessage(double input);
    }
    
    public interface Callback {
    	double apply(Slider slider, double value);
    }
}
