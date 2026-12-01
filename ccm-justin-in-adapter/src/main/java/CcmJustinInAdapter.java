package ccm;

import org.apache.camel.Exchange;
import org.apache.camel.LoggingLevel;
import org.apache.camel.Processor;
import org.apache.camel.builder.PredicateBuilder;
import org.apache.camel.builder.RouteBuilder;
import org.apache.camel.http.base.HttpOperationFailedException;
import org.apache.camel.model.dataformat.JsonLibrary;
import ccm.models.system.justin.JustinAgencyFileStatus;
import ccm.models.system.justin.JustinDemsCaseStatus;
import ccm.models.system.justin.JustinAgencyFileCaseDetail;
import ccm.models.system.justin.JustinCaseHyperlinkData;
import ccm.models.system.justin.JustinCaseHyperlinkDataList;
import ccm.models.system.justin.JustinRccCaseList;
import ccm.models.common.data.CaseHyperlinkData;
import ccm.models.common.data.CaseHyperlinkDataList;
import ccm.models.common.data.ChargeAssessmentStatus;
import ccm.models.common.data.CommonCaseList;
import ccm.models.common.versioning.Version;
import jakarta.enterprise.context.ApplicationScoped;

@ApplicationScoped
public class CcmJustinInAdapter extends RouteBuilder {
  @Override
  public void configure() throws Exception {
    version();
    getCaseHyperlink();
    //as part of jade 2425
    getCaseListHyperlink();
    // part of JADE-3025
    getPrimaryCaseByAgencyNo();
    // JADE-3349
    getPrimaryCaseByAgencyNoDetails();
  }

  private void version() {
    // use method name as route id
    String routeId = new Object() {}.getClass().getEnclosingMethod().getName();

    String path = "justin/api/v1/version";

    from("platform-http:/" + path + "?httpMethodRestrict=GET")
    .routeId(routeId)
    .streamCaching() // https://camel.apache.org/manual/faq/why-is-my-message-body-empty.html
    .process(new Processor() {
      @Override
      public void process(Exchange exchange) throws Exception {
        exchange.getMessage().setBody(Version.V1_0.toString());
      }
    })
    ;
  }

  private void getCaseHyperlink() {
    // use method name as route id
    String routeId = new Object() {}.getClass().getEnclosingMethod().getName();

    String path = "justin/api/v1/" + routeId;

    // IN: header = rcc_id
    from("platform-http:/" + path + "?httpMethodRestrict=GET")
    .routeId(routeId)
    .streamCaching() // https://camel.apache.org/manual/faq/why-is-my-message-body-empty.html

    .process(new Processor() {
      @Override
      public void process(Exchange exchange) throws Exception {
        exchange.setProperty("exchangeId",exchange.getExchangeId());
      }
    })
    .log(LoggingLevel.INFO, "Received request (exchange id: ${exchangeProperty.exchangeId}) for case hyperlink. RCC_ID: ${header.rcc_id} ...")

    // check for credentials
    .choice()
      .when(simple("${header.authorization} != 'Bearer {{justin.in.token}}'"))
        .setHeader(Exchange.HTTP_RESPONSE_CODE, constant(401))
        .setHeader(Exchange.CONTENT_TYPE, constant("application/json"))
        .process(new Processor() {
          @Override
          public void process(Exchange exchange) throws Exception {
            JustinCaseHyperlinkData body = new JustinCaseHyperlinkData();
            body.setMessage("Unauthorized.");
            exchange.getMessage().setBody(body);
          }
        })
        .marshal().json(JsonLibrary.Jackson, JustinCaseHyperlinkData.class)
        .log(LoggingLevel.ERROR,"HTTP response 401. Body: ${body}")
        .stop()
    .end()

    .setProperty("rcc_id", simple("${header.rcc_id}"))

    // check for required parameters
    .choice()
      .when(PredicateBuilder.or(
          header("rcc_id").isNull(),
          header("rcc_id").isEqualTo("")))
        .log(LoggingLevel.INFO, "RCC_ID is empty.")
        .setHeader(Exchange.HTTP_RESPONSE_CODE, constant(400))
        .setHeader(Exchange.CONTENT_TYPE, constant("application/json"))

        .process(new Processor() {
          @Override
          public void process(Exchange exchange) throws Exception {
            JustinCaseHyperlinkData body = new JustinCaseHyperlinkData();
            exchange.setProperty("errorMessage", "Required parameter (RCC_ID) is missing.");
            body.setMessage(exchange.getProperty("errorMessage", String.class));
            exchange.getMessage().setBody(body);
          }
        })
        .marshal().json(JsonLibrary.Jackson, JustinCaseHyperlinkData.class)
        .log(LoggingLevel.ERROR,"HTTP response 400. Message: ${exchangeProperty.errorMessage}")
        .log(LoggingLevel.DEBUG,"Body: ${body}")
        .stop()
        .endChoice()
    .end()

    // attempt to retrieve case id using getCaseHyperlink lookup endpoint.
    .doTry()
      .log(LoggingLevel.INFO, "Url Request for: ${exchangeProperty.rcc_id}")
      .removeHeader("CamelHttpUri")
      .removeHeader("CamelHttpBaseUri")
      .removeHeaders("CamelHttp*")
      .setHeader(Exchange.HTTP_METHOD, simple("GET"))
      .setHeader("key", simple("${exchangeProperty.rcc_id}"))
      .to("http://ccm-lookup-service/getCaseHyperlink")
      .endDoTry()
    .doCatch(HttpOperationFailedException.class)
      .setHeader(Exchange.CONTENT_TYPE, constant("application/json"))
      .process(new Processor() {
        @Override
        public void process(Exchange exchange) throws Exception {
          JustinCaseHyperlinkData body = new JustinCaseHyperlinkData();
          HttpOperationFailedException exception = exchange.getProperty(Exchange.EXCEPTION_CAUGHT, HttpOperationFailedException.class);

          if (exception.getStatusCode() == 404) {
            exchange.setProperty("errorMessage", "Case not found.");
          } else {
            exchange.setProperty("errorMessage", "Error retrieving case hyperlink.");
          }
          body.setMessage(exchange.getProperty("errorMessage", String.class));

          exchange.getMessage().setHeader(Exchange.HTTP_RESPONSE_CODE, exception.getStatusCode());
          exchange.getMessage().setBody(body);
        }
      })
      .marshal().json(JsonLibrary.Jackson, JustinCaseHyperlinkData.class)
      .log(LoggingLevel.ERROR, "HTTP response ${header.CamelHttpResponseCode}. Error message: ${exchangeProperty.errorMessage}")
      .log(LoggingLevel.DEBUG, "Body: ${body}.")
      .stop()
    .end()

    // prepare response
    .unmarshal().json(JsonLibrary.Jackson, CaseHyperlinkData.class)
    .process(new Processor() {
      @Override
      public void process(Exchange exchange) throws Exception {
        CaseHyperlinkData data = exchange.getMessage().getBody(CaseHyperlinkData.class);
        JustinCaseHyperlinkData body = new JustinCaseHyperlinkData(data);
        exchange.getMessage().setBody(body);
      }
    })
    .setHeader(Exchange.CONTENT_TYPE, constant("application/json"))
    .marshal().json(JsonLibrary.Jackson, JustinCaseHyperlinkData.class)
    .log(LoggingLevel.INFO, "Case (RCC_ID: ${exchangeProperty.rcc_id}) found.")
    .log(LoggingLevel.DEBUG, "Body: ${body}")
    ;
  }

  //as part of jade 2425
  private void getCaseListHyperlink() {
   // use method name as route id
   String routeId = new Object() {}.getClass().getEnclosingMethod().getName();
   String path = "justin/api/v1/" + routeId;

   // IN: header = rcc_id
   from("platform-http:/" + path + "?httpMethodRestrict=POST")
   .routeId(routeId)
   .streamCaching() // https://camel.apache.org/manual/faq/why-is-my-message-body-empty.html
   .log(LoggingLevel.INFO,"getCaseListHyperlink request received.")
   .log(LoggingLevel.DEBUG,"${body}")
   .process(new Processor() {
     @Override
     public void process(Exchange exchange) throws Exception {
       exchange.setProperty("exchangeId",exchange.getExchangeId());
     }
   })
   .log(LoggingLevel.INFO, "Received request (exchange id: ${exchangeProperty.exchangeId}) for case list hyperlink.")
   // check for credentials
   .choice()
     .when(simple("${header.authorization} != 'Bearer {{justin.in.token}}'"))
       .setHeader(Exchange.HTTP_RESPONSE_CODE, constant(401))
       .setHeader(Exchange.CONTENT_TYPE, constant("application/json"))
       .process(new Processor() {
         @Override
         public void process(Exchange exchange) throws Exception {
          JustinRccCaseList body = new JustinRccCaseList();
           exchange.getMessage().setBody(body);
         }
       })
       .log(LoggingLevel.DEBUG,"${body}")
       .marshal().json(JsonLibrary.Jackson, JustinRccCaseList.class)
       .log(LoggingLevel.ERROR,"HTTP response 401. Body: ${body}")
       .stop()
   .end()
   .setProperty("keys", simple("${body}"))
   .log(LoggingLevel.DEBUG,"Keys : ${exchangeProperty.keys}")
   .unmarshal().json(JsonLibrary.Jackson, JustinRccCaseList.class)
    .process(new Processor() {
      @Override
      public void process(Exchange exchange) throws Exception {
        JustinRccCaseList data = exchange.getMessage().getBody(JustinRccCaseList.class);
        CommonCaseList body = new CommonCaseList(data);
        exchange.getMessage().setBody(body);
      }
    })
    .setHeader(Exchange.CONTENT_TYPE, constant("application/json"))
    .marshal().json(JsonLibrary.Jackson, CommonCaseList.class)
    .log(LoggingLevel.INFO, "Processing Request : ${body}")
    //call to lookup service
    .doTry()
    .removeHeader("CamelHttpUri")
    .removeHeader("CamelHttpBaseUri")
    .removeHeaders("CamelHttp*")
    .setHeader(Exchange.HTTP_METHOD, simple("POST"))
    .setHeader(Exchange.CONTENT_TYPE, constant("application/json"))
    .setProperty("body_request").body()
    .to("http://ccm-lookup-service/getCaseListHyperlink")
    .endDoTry()
  .doCatch(HttpOperationFailedException.class)
    .setHeader(Exchange.CONTENT_TYPE, constant("application/json"))
    .process(new Processor() {
      @Override
      public void process(Exchange exchange) throws Exception {
        JustinCaseHyperlinkDataList body = new JustinCaseHyperlinkDataList();
        CaseHyperlinkDataList c = new CaseHyperlinkDataList();
        HttpOperationFailedException exception = exchange.getProperty(Exchange.EXCEPTION_CAUGHT, HttpOperationFailedException.class);
        
        if (exception.getStatusCode() == 404) {
          exchange.setProperty("errorMessage", "Case not found.");
        } else {
          exchange.setProperty("errorMessage", "Error retrieving case hyperlink.");
        }
        body.setMessage(exchange.getProperty("errorMessage", String.class));

        exchange.getMessage().setHeader(Exchange.HTTP_RESPONSE_CODE, exception.getStatusCode());
        exchange.getMessage().setBody(c);
      }
    })
    .marshal().json(JsonLibrary.Jackson, JustinCaseHyperlinkDataList.class)
    .log(LoggingLevel.ERROR, "HTTP response ${header.CamelHttpResponseCode}. Error message: ${exchangeProperty.errorMessage}")
    .log(LoggingLevel.DEBUG, "Body: ${body}.")
    .stop()
  .end()
 // prepare response
 .log(LoggingLevel.DEBUG, "Body got from dems: ${body}.")
 .unmarshal().json(JsonLibrary.Jackson, CaseHyperlinkDataList.class)
 .process(new Processor() {
   @Override
   public void process(Exchange exchange) throws Exception {
     CaseHyperlinkDataList data = exchange.getMessage().getBody(CaseHyperlinkDataList.class);
     //JustinCaseHyperlinkDataList body = exchange.getMessage().getBody(JustinCaseHyperlinkDataList.class);
     JustinCaseHyperlinkDataList jchd = new JustinCaseHyperlinkDataList(data);
     jchd.setMessage("");
     exchange.getMessage().setBody(jchd,JustinCaseHyperlinkDataList.class);
   }
 })
 .setHeader(Exchange.CONTENT_TYPE, constant("application/json"))
 .marshal().json(JsonLibrary.Jackson, JustinCaseHyperlinkDataList.class)
 .log(LoggingLevel.INFO, "Completed list request (exchange id: ${exchangeProperty.exchangeId})")
 .log(LoggingLevel.DEBUG, "Body: ${body}")
  ;
  }

  private void getPrimaryCaseByAgencyNo() {
    // use method name as route id
    String routeId = new Object() {}.getClass().getEnclosingMethod().getName();
    String path = "justin/api/v1/" + routeId;

    // IN: header = rcc_id
    from("platform-http:/" + path + "?httpMethodRestrict=GET")
    .routeId(routeId)
    .streamCaching() // https://camel.apache.org/manual/faq/why-is-my-message-body-empty.html

    .process(new Processor() {
      @Override
      public void process(Exchange exchange) throws Exception {
        exchange.setProperty("exchangeId",exchange.getExchangeId());
      }
    })
    .log(LoggingLevel.INFO, "Received request (exchange id: ${exchangeProperty.exchangeId}) for case. agencyIdCode: ${header.agencyIdCode}  agencyFileNumber: ${header.agencyFileNumber} ...")

    // check for credentials
    .choice()
      .when(simple("${header.authorization} != 'Bearer {{justin.in.token}}'"))
        .setHeader(Exchange.HTTP_RESPONSE_CODE, constant(401))
        .setHeader(Exchange.CONTENT_TYPE, constant("application/json"))
        .setBody(simple("Unauthorized access"))
        .log(LoggingLevel.ERROR,"HTTP response 401. Body: ${body}")
        .stop()
    .end()

    //.log(LoggingLevel.INFO,"Processing request... agencyIdCode = ${header[agencyIdCode]}")
    .process(new Processor() {
      @Override
      public void process(Exchange exchange) throws Exception {
        String agencyIdCode = (String)exchange.getIn().getHeader("agencyIdCode");
        String agencyFileNumber = (String)exchange.getIn().getHeader("agencyFileNumber");
        if (agencyFileNumber == null || agencyFileNumber.isEmpty() || agencyIdCode == null || agencyIdCode.isBlank()){
          exchange.getMessage().setHeader(Exchange.HTTP_RESPONSE_CODE, constant(400));
          log.info("required header parameters empty, returning 400");
        }
      }
    })

    // check for parameters valid
    .choice()
      .when(simple("${header.CamelHttpResponseCode} == '400'"))
        .setHeader(Exchange.HTTP_RESPONSE_CODE, constant(400))
        .setHeader(Exchange.CONTENT_TYPE, constant("application/json"))
        .setBody(simple("Required parameters are empty or missing"))
        .log(LoggingLevel.ERROR,"HTTP response 400. Body: ${body}")
        .stop()
    .end()

    .log(LoggingLevel.INFO,"Processing request primary case agency in lookup... ")

    .removeHeader("CamelHttpUri")
    .removeHeader("CamelHttpBaseUri")
    .removeHeaders("CamelHttp*")
    .setHeader(Exchange.HTTP_METHOD, simple("GET"))
    .setHeader(Exchange.CONTENT_TYPE, constant("application/json"))
    .to("http://ccm-lookup-service/getAgencyFileStatus?throwExceptionOnFailure=false")

    .log(LoggingLevel.INFO, "Body got from justin: ${body}.")
    .choice()
    .when().simple("${header.CamelHttpResponseCode} == 200")
      .setProperty("agencyFileStatus").body()
      .unmarshal().json(JsonLibrary.Jackson, ChargeAssessmentStatus.class)
      .process(new Processor() {
        @Override
        public void process(Exchange exchange) {
          ChargeAssessmentStatus status = exchange.getIn().getBody(ChargeAssessmentStatus.class);

          boolean throw404 = false;
          if (status.getRccId().isEmpty()) {
            throw404 = true;
          }
          
          if (throw404) {
            exchange.getMessage().setHeader(Exchange.HTTP_RESPONSE_CODE, constant(404));
            exchange.getMessage().setBody("Required parameters are empty or missing", String.class);
            log.info("required header parameters empty, returning 404");
          }
          else{
            exchange.setProperty("rccId", status.getRccId());
          }
        }
      })
      .setHeader("rcc_id",simple("${exchangeProperty.rccId}"))
      .toD("http://ccm-lookup-service/getPrimaryCourtCaseExists?throwExceptionOnFailure=false")
      .unmarshal().json()
      .setProperty("caseId").simple("${body[id]}")
      .setProperty("caseStatus").simple("${body[status]}")
      .process(new Processor() {
        @Override
        public void process(Exchange exchange) {
          String caseStatus = (String) exchange.getProperty("caseStatus");
          String caseId = (String) exchange.getProperty("caseId");
          
          if (caseStatus.isEmpty()) {
            log.info("case status empty");
            exchange.getMessage().setHeader(Exchange.HTTP_RESPONSE_CODE, constant(404));
            exchange.getMessage().setBody("DEMS case not found", String.class);
            log.info("No DEMS case found, returning 404");
          }
          else if (!caseStatus.equalsIgnoreCase("Active")) {
            log.info("case status not Active");
            exchange.getMessage().setHeader(Exchange.HTTP_RESPONSE_CODE, constant(404));
            exchange.getMessage().setBody("Inactive case returned", String.class);
            log.info("Inactive case found, returning 404");
          }
          else{
            exchange.getMessage().setBody(caseId);
          }
        }})
    .otherwise()
      .setHeader(Exchange.HTTP_RESPONSE_CODE, constant(404))
      .setHeader(Exchange.CONTENT_TYPE, constant("application/json"))
      .setBody(simple("Agency File not found"))
      .log(LoggingLevel.ERROR,"HTTP response 404. Body: ${body}")
      .stop()
    .end()
    
    // check for parameters valid
    .choice()
      .when(simple("${header.CamelHttpResponseCode} == '404'"))
        .setHeader(Exchange.HTTP_RESPONSE_CODE, constant(404))
        .setHeader(Exchange.CONTENT_TYPE, constant("application/json"))
        .log(LoggingLevel.ERROR,"HTTP response 404. Body: ${body}")
    .end()

    .log(LoggingLevel.INFO,"Complete get primary case by agency no.")
    ;
  }


  private void getPrimaryCaseByAgencyNoDetails() {
    // use method name as route id
    String routeId = new Object() {}.getClass().getEnclosingMethod().getName();
    String path = "justin/api/v1/" + routeId;

    // IN: header = rcc_id
    from("platform-http:/" + path + "?httpMethodRestrict=GET")
    .routeId(routeId)
    .streamCaching() // https://camel.apache.org/manual/faq/why-is-my-message-body-empty.html

    .process(new Processor() {
      @Override
      public void process(Exchange exchange) throws Exception {
        exchange.setProperty("exchangeId",exchange.getExchangeId());
      }
    })
    .log(LoggingLevel.INFO, "Received request (exchange id: ${exchangeProperty.exchangeId}) for case details. agencyIdCode: ${header.agencyIdCode}  agencyFileNumber: ${header.agencyFileNumber} ...")

    // check for credentials
    .choice()
      .when(simple("${header.authorization} != 'Bearer {{justin.in.token}}'"))
        .setHeader(Exchange.HTTP_RESPONSE_CODE, constant(401))
        .setHeader(Exchange.CONTENT_TYPE, constant("application/json"))
        .setBody(simple("Unauthorized access"))
        .log(LoggingLevel.ERROR,"HTTP response 401. Body: ${body}")
        .stop()
    .end()

    //.log(LoggingLevel.INFO,"Processing request... agencyIdCode = ${header[agencyIdCode]}")
    .process(new Processor() {
      @Override
      public void process(Exchange exchange) throws Exception {
        String agencyIdCode = (String)exchange.getIn().getHeader("agencyIdCode");
        String agencyFileNumber = (String)exchange.getIn().getHeader("agencyFileNumber");
        if (agencyFileNumber == null || agencyFileNumber.isEmpty() || agencyIdCode == null || agencyIdCode.isBlank()){
          exchange.getMessage().setHeader(Exchange.HTTP_RESPONSE_CODE, constant(400));
          log.info("required header parameters empty, returning 400");
        }
      }
    })

    // check for parameters valid
    .choice()
      .when(simple("${header.CamelHttpResponseCode} == '400'"))
        .setHeader(Exchange.HTTP_RESPONSE_CODE, constant(400))
        .setHeader(Exchange.CONTENT_TYPE, constant("application/json"))
        .setBody(simple("Required parameters are empty or missing"))
        .log(LoggingLevel.ERROR,"HTTP response 400. Body: ${body}")
        .stop()
    .end()

    .log(LoggingLevel.INFO,"Processing request primary case agency in lookup... ")

    .removeHeader("CamelHttpUri")
    .removeHeader("CamelHttpBaseUri")
    .removeHeaders("CamelHttp*")
    .setHeader(Exchange.HTTP_METHOD, simple("GET"))
    .setHeader(Exchange.CONTENT_TYPE, constant("application/json"))
    .to("http://ccm-lookup-service/getAgencyFileStatus?throwExceptionOnFailure=false")
    .log(LoggingLevel.INFO, "Headers: ${headers}")
    .log(LoggingLevel.INFO, "Body got from justin: ${body}.")
    .choice()
    .when().simple("${header.CamelHttpResponseCode} == 200")
      // file found
      .setProperty("agencyFileStatus", jsonpath("$.chargeAssessmentStatus"))
      .setProperty("rccId", jsonpath("$.rccId"))
      .log(LoggingLevel.INFO, "agency file found, parsing response...")
    .endChoice()
    .when().simple("${header.CamelHttpResponseCode} == 404")
      .setProperty("message", jsonpath("$.message"))
      .log(LoggingLevel.INFO, "Agency File not found")
    .endChoice()
    .otherwise()
      .setProperty("message", simple("${header.CamelHttpResponseCode} ${header.CamelHttpResponseText}"))
    .end()

    .process(new Processor() {
    @Override
    public void process(Exchange ex) {
      String agencyFileStatus = (String) ex.getProperty("agencyFileStatus");
      String rccId = (String) ex.getProperty("rccId");
      String messsage = (String) ex.getProperty("message");
      JustinAgencyFileStatus justinAgencyStatus = new JustinAgencyFileStatus(agencyFileStatus, messsage, rccId);
      ex.getMessage().setBody(justinAgencyStatus);
    }})
    .setProperty("justinAgencyFileStatus", simple("${body}"))
    .marshal().json(JsonLibrary.Jackson, JustinAgencyFileStatus.class)
    .log(LoggingLevel.INFO, "justin response: ${body}")

    .choice()
    .when(simple("${header.CamelHttpResponseCode} == 200 && ${exchangeProperty.rccId} != null"))
      .setHeader("rcc_id",simple("${exchangeProperty.rccId}"))
      .toD("http://ccm-lookup-service/getPrimaryCourtCaseExists?throwExceptionOnFailure=false")
      .log(LoggingLevel.INFO, "Body got from dems: ${body}.")
      .unmarshal().json()
      .setProperty("caseId").simple("${body[id]}")
      .setProperty("caseStatus").simple("${body[status]}")
      .process(new Processor() {
        @Override
        public void process(Exchange exchange) {
          String caseStatus = (String) exchange.getProperty("caseStatus");
          String caseId = (String) exchange.getProperty("caseId");
          JustinDemsCaseStatus demsCaseStatus = new JustinDemsCaseStatus(caseId, null, caseStatus);
          int responseCode = (int)exchange.getMessage().getHeader("CamelHttpResponseCode");
          String responseText = (String)exchange.getMessage().getHeader("CamelHttpResponseText");

          if(responseCode == 404 || caseId == "") {
            exchange.setProperty("message", "Dems Case Not Found");
            demsCaseStatus.setId(null);
            demsCaseStatus.setStatus(null);
            demsCaseStatus.setMessage("Dems Case Not Found");
          } else if(responseCode > 299) {
            String message = String.format("%d %s", responseCode, responseText);
            exchange.setProperty("message", message);
            demsCaseStatus.setMessage(message);
          }
          exchange.getMessage().setBody(demsCaseStatus);
        }})
        .setProperty("demsCaseStatus", simple("${body}"))
        .marshal().json(JsonLibrary.Jackson, JustinDemsCaseStatus.class)
        .log(LoggingLevel.INFO, "dems response: ${body}")

    .otherwise()
      .process(new Processor() {
        @Override
        public void process(Exchange exchange) {
          JustinDemsCaseStatus demsCaseStatus = new JustinDemsCaseStatus(null, null, null);
          exchange.getMessage().setBody(demsCaseStatus);
        }})
        .setProperty("demsCaseStatus", simple("${body}"))
        .marshal().json(JsonLibrary.Jackson, JustinDemsCaseStatus.class)
        .log(LoggingLevel.INFO, "dems response: ${body}")

    .end()

    // set the agencyDetail object to return the details of the lookup.
    .process(new Processor() {
      @Override
      public void process(Exchange exchange) {
        JustinAgencyFileStatus justinAgencyFileStatus = (JustinAgencyFileStatus)exchange.getProperty("justinAgencyFileStatus", JustinAgencyFileStatus.class);
        JustinDemsCaseStatus demsCaseStatus = (JustinDemsCaseStatus)exchange.getProperty("demsCaseStatus", JustinDemsCaseStatus.class);
        JustinAgencyFileCaseDetail agencyDetail = new JustinAgencyFileCaseDetail();
        agencyDetail.setJustinRcc(justinAgencyFileStatus);
        agencyDetail.setDemsCase(demsCaseStatus);
        
        exchange.getMessage().setBody(agencyDetail);
      }
    })
    .marshal().json(JsonLibrary.Jackson, JustinAgencyFileCaseDetail.class)

    .log(LoggingLevel.INFO, "call response: ${body}")
    .log(LoggingLevel.INFO,"Complete get primary case by agency no.")
    ;
  }




}