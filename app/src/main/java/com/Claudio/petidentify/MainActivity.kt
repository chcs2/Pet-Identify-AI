package com.Claudio.petidentify

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Button
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.pytorch.IValue
import org.pytorch.LiteModuleLoader
import org.pytorch.Module
import org.pytorch.torchvision.TensorImageUtils
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var imageViewOriginal: ImageView
    private lateinit var imageViewResult: ImageView
    private var selectedBitmap: Bitmap? = null
    private var model: Module? = null

    // Executor para rodar tarefas pesadas de IA fora da Main Thread (Evita fechar o app)
    private val backgroundExecutor = Executors.newSingleThreadExecutor()

    private val pickImageLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            val imageUri: Uri? = result.data?.data
            imageUri?.let {
                try {
                    val inputStream = contentResolver.openInputStream(it)
                    val original = BitmapFactory.decodeStream(inputStream)
                    selectedBitmap = Bitmap.createScaledBitmap(original, 256, 256, true)
                    imageViewOriginal.setImageBitmap(selectedBitmap)
                } catch (e: Exception) {
                    e.printStackTrace()
                    Toast.makeText(this, "Erro ao carregar imagem: ${e.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        imageViewOriginal = findViewById(R.id.imageViewOriginal)
        imageViewResult = findViewById(R.id.imageViewResult)
        val btnSelectImage = findViewById<Button>(R.id.btnSelectImage)
        val btnSegment = findViewById<Button>(R.id.btnSegment)

        // Carrega o modelo de IA em segundo plano para o aplicativo abrir sem travar ou fechar
        backgroundExecutor.execute {
            try {
                val modelPath = assetFilePath(this, "unet_pet.ptl")
                val file = File(modelPath)

                if (file.exists() && file.length() > 0L) {
                    model = LiteModuleLoader.load(modelPath)
                    runOnUiThread {
                        Toast.makeText(this, "IA pronta para uso!", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    runOnUiThread {
                        showErrorDialog("Arquivo corrompido", "O arquivo unet_pet.ptl está vazio ou inválido nos assets.")
                    }
                }
            } catch (e: Throwable) {
                e.printStackTrace()
                runOnUiThread {
                    showErrorDialog("Erro de Compatibilidade", "O arquivo .ptl não pôde ser lido pelo motor do PyTorch.\n\nDetalhes: ${e.message}")
                }
            }
        }

        btnSelectImage.setOnClickListener {
            val intent = Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
            pickImageLauncher.launch(intent)
        }

        btnSegment.setOnClickListener {
            if (selectedBitmap == null) {
                Toast.makeText(this, "Selecione uma imagem primeiro!", Toast.LENGTH_SHORT).show()
            } else if (model == null) {
                Toast.makeText(this, "Aguarde: O modelo de IA ainda está carregando...", Toast.LENGTH_LONG).show()
            } else {
                selectedBitmap?.let { bitmap ->
                    // Executa o processamento pesado na thread paralela
                    backgroundExecutor.execute {
                        runInference(bitmap)
                    }
                }
            }
        }
    }

    private fun runInference(bitmap: Bitmap) {
        model?.let { aiModel ->
            try {
                val inputTensor = TensorImageUtils.bitmapToFloat32Tensor(
                    bitmap,
                    TensorImageUtils.TORCHVISION_NORM_MEAN_RGB,
                    TensorImageUtils.TORCHVISION_NORM_STD_RGB
                )

                val outputTensor = aiModel.forward(IValue.from(inputTensor)).toTensor()
                val scores = outputTensor.dataAsFloatArray

                val width = bitmap.width
                val height = bitmap.height
                val resultBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                val frameSize = width * height

                for (y in 0 until height) {
                    for (x in 0 until width) {
                        val index = y * width + x

                        if (index < frameSize && (index + 2 * frameSize) < scores.size) {
                            val class0 = scores[index]
                            val class1 = scores[index + frameSize]
                            val class2 = scores[index + 2 * frameSize]

                            var maxClass = 0
                            var maxScore = class0

                            if (class1 > maxScore) {
                                maxScore = class1
                                maxClass = 1
                            }
                            if (class2 > maxScore) {
                                maxScore = class2
                                maxClass = 2
                            }

                            val color = when (maxClass) {
                                0 -> Color.RED
                                1 -> Color.GREEN
                                2 -> Color.BLUE
                                else -> Color.BLACK
                            }
                            resultBitmap.setPixel(x, y, color)
                        } else {
                            resultBitmap.setPixel(x, y, Color.BLACK)
                        }
                    }
                }

                runOnUiThread {
                    imageViewResult.setImageBitmap(resultBitmap)
                    Toast.makeText(this, "Segmentação Concluída!", Toast.LENGTH_SHORT).show()
                }

            } catch (e: Exception) {
                e.printStackTrace()
                runOnUiThread {
                    showErrorDialog("Erro de Processamento", "A imagem enviada gerou uma falha matemática na rede: ${e.message}")
                }
            }
        }
    }

    private fun assetFilePath(context: Context, assetName: String): String {
        val file = File(context.filesDir, assetName)
        if (file.exists() && file.length() > 0L) return file.absolutePath

        context.assets.open(assetName).use { inputStream ->
            FileOutputStream(file).use { outputStream ->
                val buffer = ByteArray(4 * 1024)
                var read: Int
                while (inputStream.read(buffer).also { read = it } != -1) {
                    outputStream.write(buffer, 0, read)
                }
                outputStream.flush()
            }
        }
        return file.absolutePath
    }

    private fun showErrorDialog(title: String, message: String) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("OK", null)
            .show()
    }

    override fun onDestroy() {
        super.onDestroy()
        backgroundExecutor.shutdown()
    }
}