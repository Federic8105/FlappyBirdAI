/**
 * @author Federico Sabbatani
 */

package flappyBirdAI.ai;

import flappyBirdAI.persistence.BadFileFormatException;
import flappyBirdAI.utils.Matrix;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonArray;
import com.google.gson.JsonSyntaxException;
import com.google.gson.reflect.TypeToken;
import java.lang.reflect.Type;
import java.io.Serializable;
import java.util.List;
import java.util.Arrays;
import java.util.Objects;
import java.util.Random;
import java.util.StringJoiner;

public class BirdBrain implements Serializable {
	
	private static final long serialVersionUID = 1L;
	
	// Random condiviso per tutte le operazioni di mutazione
	private static final Random RANDOM = new Random();

	// --- Costanti di Configurazione ---
	
	// Versione del formato JSON dei pesi della rete neurale
	// Da incrementare se cambia qualcosa che altera il significato dei pesi (ordine input, normalizzazione, attivazione)
	private static final int FORMAT_VERSION = 1;
	
	// Ordine degli input = ordine delle colonne della prima matrice dei pesi (e dei file salvati)
	// IN_* devono corrispondere agli indici di INPUT_ORDER
	private static final List<String> INPUT_ORDER = List.of("yBird", "vyBird", "yCenterTubeHole", "xDistBirdTube");
	public static final int IN_Y_BIRD = 0, IN_VY_BIRD = 1, IN_Y_CENTER_TUBE_HOLE = 2, IN_X_DIST_BIRD_TUBE = 3;
	public static final int NUM_INPUT = INPUT_ORDER.size();

    // Numero di neuroni per ogni layer della rete neurale
    private static final List<Integer> V_NEURONS = List.of(4, 4, 1);
    private static final int NUM_LAYERS = V_NEURONS.size();

    private static final int WEIGHT_MIN_VALUE = -1, WEIGHT_MAX_VALUE = 1;
    private static final double WEIGHT_UPDATE_STEP = 0.0001;
    
    // --- Campi di Stato ---

    // una matrice per ogni layer della rete neurale
    // num righe = numero di neuroni nel layer (num output), num colonne = num di input del layer (num neuroni layer precedente o num input se primo layer)
    private final Matrix[] weights = new Matrix[NUM_LAYERS];
    
    // --- Costruttori ---

    public BirdBrain() {
        setRandomWeights();
    }
    
    public BirdBrain(BirdBrain otherBrain) throws NullPointerException {
    	Objects.requireNonNull(otherBrain, "Brain Cannot be Null");
    	
    	// copia profonda dei pesi della rete neurale
    	for (int i = 0; i < otherBrain.weights.length; ++i) {
            Matrix otherMatrix = otherBrain.weights[i];
            Matrix newMatrix = new Matrix(otherMatrix.getNRows(), otherMatrix.getNCols());
            for (int r = 0; r < otherMatrix.getNRows(); ++r) {
                for (int c = 0; c < otherMatrix.getNCols(); ++c) {
                    newMatrix.set(r, c, otherMatrix.get(r, c));
                }
            }
            weights[i] = newMatrix;
        }
	}
    
    // --- Factory Method da JSON ---
    
    // Converte una stringa JSON in un BirdBrain
  	public static BirdBrain fromJson(String json) throws NullPointerException, BadFileFormatException {
  		Objects.requireNonNull(json, "JSON String Cannot be Null");

  		try {
  			JsonObject brainJson = new Gson().fromJson(json, JsonObject.class);
  			return fromJsonObject(brainJson);
  		} catch (JsonSyntaxException e) {
  			throw new BadFileFormatException("Invalid JSON: " + e.getMessage(), e);
  		}
  	}
    
    private static BirdBrain fromJsonObject(JsonObject brainJson) throws NullPointerException, BadFileFormatException {
    	Objects.requireNonNull(brainJson, "JSON Object Cannot be Null");
    	
    	// Verifica la presenza dei campi richiesti nel JSON
    	if (!brainJson.has("formatVersion")) {
    		throw new BadFileFormatException("Missing 'formatVersion' Field in JSON");
    	}
    	if (!brainJson.has("nInputs")) {
    		throw new BadFileFormatException("Missing 'nInputs' Field in JSON");
	    }
    	if (!brainJson.has("inputKeys")) {
			throw new BadFileFormatException("Missing 'inputKeys' Field in JSON");
	    }
    	if (!brainJson.has("nNeurons")) {
    		throw new BadFileFormatException("Missing 'nNeurons' Field in JSON");
    	}
    	if (!brainJson.has("weights")) {
			throw new BadFileFormatException("Missing 'weights' Field in JSON");
		}
    	
    	int jsonVersion = brainJson.get("formatVersion").getAsInt();
    	if (jsonVersion != FORMAT_VERSION) {
    		throw new BadFileFormatException("Incompatible Format Version: Expected " + FORMAT_VERSION + ", Found " + jsonVersion);
    	}
    	
	    int jsonNInputs = brainJson.get("nInputs").getAsInt();
	    if (jsonNInputs != NUM_INPUT) {
	        throw new BadFileFormatException("Incompatible Input Size: Expected " + NUM_INPUT + ", Found " + jsonNInputs);
	    }
	    
	    Gson gson = new Gson();
	    Type typeStringList = new TypeToken<List<String>>() {}.getType();
	    List<String> jsonInputKeys = gson.fromJson(brainJson.get("inputKeys"), typeStringList);
	    
	    if (!INPUT_ORDER.equals(jsonInputKeys)) {
	    	throw new BadFileFormatException("Incompatible Input Keys: Expected " + INPUT_ORDER + ", Found " + jsonInputKeys);
	    }
	    
	    Type typeIntegerList = new TypeToken<List<Integer>>() {}.getType();
	    List<Integer> jsonNNeurons = gson.fromJson(brainJson.get("nNeurons"), typeIntegerList);
	    if (!jsonNNeurons.equals(V_NEURONS)) {
	        throw new BadFileFormatException("Incompatible Neural Network Structure: Expected " + V_NEURONS + ", Found " + jsonNNeurons);
	    }
	    
	    BirdBrain brain = new BirdBrain(); // ha dei pesi random ma vengono sovrascritti
	    JsonArray weightsArray = brainJson.getAsJsonArray("weights");
	    if (weightsArray.size() != NUM_LAYERS) {
	        throw new BadFileFormatException("Incompatible Number of Layers: Expected " + NUM_LAYERS + ", Found " + weightsArray.size());
	    }
	    
	    Matrix m;
	    for (int i = 0; i < NUM_LAYERS; ++i) {
	        try {
	            m = Matrix.fromJson(weightsArray.get(i).getAsJsonObject());
	        } catch (IllegalArgumentException | IllegalStateException e) {
	            throw new BadFileFormatException("Invalid Weights Matrix " + i + ": " + e.getMessage(), e);
	        }

	        int expectedCols = i > 0 ? V_NEURONS.get(i - 1) : NUM_INPUT;
	        if (m.getNRows() != V_NEURONS.get(i) || m.getNCols() != expectedCols) {
	            throw new BadFileFormatException("Incompatible Weights Matrix " + i + " Size");
	        }
	        
	        brain.weights[i] = m;
	    }
	    
	    return brain;
	}
    
    // --- Logica Rete Neurale ---
    
    public boolean think(double[] vInputs) throws NullPointerException, IllegalArgumentException {
    	Objects.requireNonNull(vInputs, "Inputs Cannot be Null");
    	if (vInputs.length != NUM_INPUT) {
    		throw new IllegalArgumentException("Incorrect Number of Inputs");
    	}
    	
    	// Normalizzazione degli input tra -1 e +1
    	double[] in = normalize(vInputs), out;
    	Matrix w;
    	double sum;
    	
    	for (int l = 0; l < NUM_LAYERS; l++) {
    		// Matrice dei pesi del layer corrente
    		w = weights[l];
    		out = new double[w.getNRows()];
    		// Moltiplicazione matrice dei pesi per il vettore colonna di input del layer corrente
    		for (int r = 0; r < w.getNRows(); r++) {
    			sum = 0;
    			for (int c = 0; c < w.getNCols(); c++) {
    				sum += w.get(r, c) * in[c];
    			}
    			// Funzione di attivazione Sigmoid per ottenere un output tra 0 e 1
    			out[r] = sigmoid(sum);
    		}
    		// L'output del layer corrente diventa l'input per il layer successivo
    		in = out;
    	}
    	
    	// Output finale della rete neurale (ultimo layer) è un singolo valore tra 0 e 1
    	// che rappresenta la probabilità di saltare (jump) o meno. Se > 0.5 allora il Bird salta, altrimenti no.
    	return in[0] > 0.5;
    }
    
    // --- Gestione Pesi ---
    
    private void setRandomWeights() {
        int nRows, nCols;
        for (int i = 0; i < NUM_LAYERS; ++i) {
            nRows = V_NEURONS.get(i);
            nCols = i > 0 ? V_NEURONS.get(i - 1) : NUM_INPUT;
            weights[i] = new Matrix(nRows, nCols);
            for (int j = 0; j < weights[i].getNRows(); ++j) {
                for (int k = 0; k < weights[i].getNCols(); ++k) {
                    weights[i].set(j, k, WEIGHT_MIN_VALUE + (WEIGHT_MAX_VALUE - WEIGHT_MIN_VALUE) * RANDOM.nextDouble());
                }
            }
        }

    }

    public void updateWeights() {
        double updateWeightValue;

        for (Matrix mWeight : weights) {
            for (int j = 0; j < mWeight.getNRows(); ++j) {
                for (int k = 0; k < mWeight.getNCols(); ++k) {

                    if (RANDOM.nextInt(0, 1 + 1) == 1) {
                        updateWeightValue = -WEIGHT_UPDATE_STEP;
                    } else {
                        updateWeightValue = WEIGHT_UPDATE_STEP;
                    }

                    if (mWeight.get(j, k) + updateWeightValue > WEIGHT_MAX_VALUE || mWeight.get(j, k) + updateWeightValue < WEIGHT_MIN_VALUE) {
                        updateWeightValue = -updateWeightValue;
                    }

                    mWeight.set(j, k, mWeight.get(j, k) + updateWeightValue);
                }
            }
        }
    }
    
    // --- Funzioni di Supporto Interne alla Rete Neurale ---

    // Normalizzazione Min-Max dei Valori di input Tra -1 e +1
    private static double[] normalize(double[] v) {
    	double min = v[0], max = v[0];
    	// Trovare il Valore Massimo e Minimo dell'Array di input
    	for (double x : v) {
    		if (x < min) min = x;
    		if (x > max) max = x;
    	}
    	
    	double[] normalizedV = new double[v.length];
    	for (int i = 0; i < v.length; ++i) {
    		normalizedV[i] = 2 * ((v[i] - min) / (max - min)) - 1;
    	}
    	
    	return normalizedV;
    }

    // Funzione di Attivazione (Sigmoid) --> Result Range: 0 - 1
    private static double sigmoid(double x) {
        return 1 / (1 + Math.exp(-x));
    }
    
    // --- JSON Serialization ---
    
    public String toJson() {
    	// setPrettyPrinting() crea Json con indentazione (altrimenti tutto su una riga)
    	Gson gson = new GsonBuilder().setPrettyPrinting().create();
        return gson.toJson(createJsonObject());
    }
    
    private JsonObject createJsonObject() {
        Gson gson = new Gson();
        JsonObject brainJson = new JsonObject();
        
        brainJson.addProperty("formatVersion", FORMAT_VERSION);
        brainJson.addProperty("nInputs", NUM_INPUT);
        brainJson.add("inputKeys", gson.toJsonTree(INPUT_ORDER));
        brainJson.add("nNeurons", gson.toJsonTree(V_NEURONS));
        brainJson.addProperty("nLayers", NUM_LAYERS);
        brainJson.addProperty("maxValue", WEIGHT_MAX_VALUE);
        brainJson.addProperty("minValue", WEIGHT_MIN_VALUE);
        brainJson.addProperty("updateWeightABSValue", WEIGHT_UPDATE_STEP);
        
        JsonArray weightsArray = new JsonArray();
        for (Matrix m : weights) {
            weightsArray.add(m.toJson());
        }
        brainJson.add("weights", weightsArray);
        
        return brainJson;
    }
    
    // --- Object Methods Override ---
    
    @Override
	public int hashCode() {
		return Arrays.hashCode(weights);
	}

	@Override
	public boolean equals(Object obj) {
		if (this == obj) {
			return true;
		}
		if (obj == null || getClass() != obj.getClass()) {
			return false;
		}
		
		BirdBrain other = (BirdBrain) obj;
		// basta Arrays.equals perché Matrix implementa correttamente equals e hashCode e array è di solo oggetti Matrix e non un array di array
		return Arrays.equals(weights, other.weights);
	}

	@Override
    public String toString() {
		StringJoiner sj = new StringJoiner(System.lineSeparator(), "Brain --> Weights:" + System.lineSeparator(), "");

		for (int i = 0; i < weights.length; ++i) {
			sj.add("Layer " + (i + 1) + ":" + System.lineSeparator() + weights[i]);
		}

		return sj.toString();
	}
    
}